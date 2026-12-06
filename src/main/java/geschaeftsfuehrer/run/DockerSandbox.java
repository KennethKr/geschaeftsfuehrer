package geschaeftsfuehrer.run;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import geschaeftsfuehrer.secrets.Keychain;
import geschaeftsfuehrer.secrets.TokenSource;

/**
 * Runs one agent in one container. The container gets the Claude token and nothing for GitHub;
 * it can reach the internet but not private networks.
 */
public class DockerSandbox {

    /** What a repo's runs are built on when the repo names nothing: Node, for JavaScript and TypeScript. */
    public static final String DEFAULT_BASE = "node:22-bookworm-slim";

    /**
     * The phone a run gets: Android 14 as a container. It has to run privileged, so the agent is kept
     * from becoming root in it: a production-style build refuses adb root, su is blocked, and adb
     * accepts only the run's own key.
     */
    public static final String PHONE_IMAGE = "redroid/redroid:14.0.0_64only-latest";

    /** The image for repos that name no base image. */
    public static final String DEFAULT_IMAGE = image(null);
    /**
     * The start of every run network's interface name on the VM. Linux allows such a name 15
     * characters, so it is short, and run numbers up to nine digits fit after it.
     */
    private static final String BRIDGE_PREFIX = "gf-run";

    /**
     * Drops traffic from run networks to private ranges, so an agent reaches the internet but not
     * the Mac or its home network. Containers on the same run's network may talk; traffic between
     * two runs' networks is dropped by Docker, which keeps networks apart. The VM forgets this on restart.
     */
    static final String FIREWALL = String.join("\n",
            "apk add --no-cache iptables >/dev/null",
            "iptables -N GESCHAEFTSFUEHRER-SANDBOX 2>/dev/null || iptables -F GESCHAEFTSFUEHRER-SANDBOX",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -o " + BRIDGE_PREFIX + "+ -j RETURN",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 10.0.0.0/8 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 172.16.0.0/12 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 192.168.0.0/16 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 169.254.0.0/16 -j DROP",
            "iptables -C DOCKER-USER -i " + BRIDGE_PREFIX + "+ -j GESCHAEFTSFUEHRER-SANDBOX 2>/dev/null"
                    + " || iptables -I DOCKER-USER -i " + BRIDGE_PREFIX + "+ -j GESCHAEFTSFUEHRER-SANDBOX");

    /**
     * Headless runs end the moment the agent stops talking, so anything that waits for a later
     * resume (scheduling tools, background shells) would lose its work.
     */
    private static final String AGENT = "exec claude -p ${GESCHAEFTSFUEHRER_RESUME:+--resume \"$GESCHAEFTSFUEHRER_RESUME\"}"
            + " --output-format stream-json --verbose"
            + " --dangerously-skip-permissions"
            + " --disallowed-tools ScheduleWakeup CronCreate CronDelete CronList"
            + " < /geschaeftsfuehrer/prompt.md";

    /**
     * What a container needs: the clone to work in, the prompt, the skills, somewhere to leave
     * issue drafts, the model to run on (null leaves that to the CLI), whose name its commits carry,
     * whether a phone of its own runs beside it, the database of its own or null, and where it
     * saves screenshots, or null.
     */
    public record Job(long runId, String image, Path repo, Path input, Path skills, Path issues, String model,
            String authorName, String authorEmail, Conversation conversation, boolean phone,
            SupabaseStack.Started database, Path screenshots) {

        public Job(long runId, String image, Path repo, Path input, Path skills, Path issues, String model,
                String authorName, String authorEmail, Conversation conversation, boolean phone) {
            this(runId, image, repo, input, skills, issues, model, authorName, authorEmail, conversation, phone, null, null);
        }
    }

    /** Where the agent saves screenshots, inside its container. */
    static final String SCREENSHOTS = "/geschaeftsfuehrer-screenshots";

    /**
     * A conversation the agent's session is kept in, so a later run can continue it.
     *
     * @param resume the session to continue, or null to start one
     */
    public record Conversation(Path directory, String resume) {}

    /**
     * How long a run may take in total, how long the agent may be silent, and how long a phone may
     * take to finish starting.
     */
    public record Limits(Duration total, Duration silence, Duration phoneBoot) {

        public Limits(Duration total, Duration silence) {
            this(total, silence, Duration.ofMinutes(2));
        }
    }

    public enum End { EXITED, STOPPED, TIMED_OUT, WENT_SILENT }

    public record Exit(End end, int exitCode) {}

    public static class SandboxFailed extends Exception {

        SandboxFailed(String message) {
            super(message);
        }
    }

    private final String docker;
    private final Path dataDir;
    private final TokenSource claudeToken;
    private final Limits limits;
    private final Colima colima;

    public DockerSandbox(String docker, Path dataDir, TokenSource claudeToken, Limits limits, Colima colima) {
        this.docker = docker;
        this.dataDir = dataDir;
        this.claudeToken = claudeToken;
        this.limits = limits;
        this.colima = colima;
    }

    /** Whether runs can have a phone here. */
    public boolean canRunPhones() {
        return colima.canRunPhones();
    }

    /** Makes sure the VM runs happen in is up. Call before anything else docker is asked to do for a run. */
    public void ensureEngine(Consumer<String> log) throws SandboxFailed {
        colima.ensureRunning(log);
    }

    /**
     * The image a run uses: the agent's own tools on top of a base image. It is named after a
     * hash of the bundled recipe and the base's name, so a change to either is an image that
     * does not exist yet, and gets built.
     *
     * @param base the repo's base image, or null for the default
     */
    public static String image(String base) {
        return "geschaeftsfuehrer-agent:" + hash(dockerfile() + "\n" + (base == null ? DEFAULT_BASE : base));
    }

    /**
     * Makes sure the image for a base exists, building it from the bundled recipe if needed.
     * Answers the image to run.
     *
     * @param base the repo's base image, or null for the default
     */
    public String ensureImage(String base, Consumer<String> log) throws SandboxFailed {
        String image = image(base);
        if (docker("inspect image", line -> { }, "image", "inspect", image).ok()) {
            return image;
        }
        String on = base == null ? DEFAULT_BASE : base;
        log.accept("Building the agent's image on " + on + " (first run on this base only)…");
        Path context = dataDir.resolve("agent-image");
        try (InputStream dockerfile = DockerSandbox.class.getResourceAsStream("/agent-image/Dockerfile")) {
            Files.createDirectories(context);
            Files.copy(dockerfile, context.resolve("Dockerfile"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // --pull, so a rebuilt image gets the base as it is now and not as this machine last saw it.
        if (!docker("build", log, "build", "--pull", "--build-arg", "BASE=" + on, "--tag", image,
                context.toString()).ok()) {
            throw new SandboxFailed("Building the agent's image on " + on + " failed."
                    + " A base image must exist and be Debian or Ubuntu based.");
        }
        return image;
    }

    /** Removes the image built on a base, so the next run builds it again on the base as it is by then. */
    public void forgetImage(String base) {
        try {
            docker("remove image", line -> { }, "image", "rm", image(base));
        } catch (SandboxFailed e) {
            // No docker to ask means no image to remove.
        }
    }

    /**
     * Creates the run's own network and puts the firewall in place. Everything the run starts sits on
     * that network and nothing else does. Call before the run's containers start.
     */
    public void ensureNetwork(long runId, Consumer<String> log) throws SandboxFailed {
        if (!docker("create network", log, "network", "create", network(runId), "--driver", "bridge",
                "--opt", "com.docker.network.bridge.name=" + BRIDGE_PREFIX + runId).ok()) {
            throw new SandboxFailed("Creating the run's network failed.");
        }
        if (!docker("firewall", log, "run", "--rm", "--network", "host", "--privileged", "--cap-add", "NET_ADMIN",
                "alpine:3", "sh", "-ec", FIREWALL).ok()) {
            removeNetwork(runId);
            throw new SandboxFailed("Blocking private networks for the sandbox failed, so the run was not started.");
        }
    }

    /**
     * Runs the agent to the end, handing over each line it prints. Stops the container when asked to,
     * when it runs too long, or when it has printed nothing for too long.
     */
    public Exit run(Job job, Consumer<String> onLine, BooleanSupplier stopRequested)
            throws SandboxFailed, InterruptedException {
        String token = claudeToken.token().orElseThrow(
                () -> new SandboxFailed("No Claude token. Run " + Keychain.STORE_CLAUDE_TOKEN));
        Process container;
        try {
            // The token goes into the docker client's environment; `--env NAME` passes it on by name only.
            Map<String, String> environment = new java.util.HashMap<>(colima.environment());
            environment.put("CLAUDE_CODE_OAUTH_TOKEN", token);
            container = Processes.start(runCommand(docker, job), environment, null);
        } catch (IOException e) {
            throw new SandboxFailed("Docker could not be started: " + e.getMessage());
        }
        AtomicLong lastOutput = new AtomicLong(System.nanoTime());
        Thread reader = Thread.ofVirtual().start(() -> {
            try (BufferedReader output = Processes.reader(container)) {
                for (String line = output.readLine(); line != null; line = output.readLine()) {
                    lastOutput.set(System.nanoTime());
                    onLine.accept(line);
                }
            } catch (IOException e) {
                // The container is gone; whatever was read has been handed over.
            }
        });
        long started = System.nanoTime();
        End end = End.EXITED;
        while (!container.waitFor(50, TimeUnit.MILLISECONDS)) {
            if (end == End.EXITED) {
                end = reasonToStop(started, lastOutput.get(), stopRequested);
                if (end != End.EXITED) {
                    stop(job.runId());
                }
            }
        }
        reader.join();
        return new Exit(end, container.exitValue());
    }

    /** Why a container that is still going should be stopped now; {@link End#EXITED} means it should not. */
    private End reasonToStop(long started, long lastOutput, BooleanSupplier stopRequested) {
        long now = System.nanoTime();
        if (stopRequested.getAsBoolean()) {
            return End.STOPPED;
        }
        if (now - started > limits.total().toNanos()) {
            return End.TIMED_OUT;
        }
        return now - lastOutput > limits.silence().toNanos() ? End.WENT_SILENT : End.EXITED;
    }

    /**
     * Starts the run's phone on the run's network, where the agent finds it as {@code phone}, and waits
     * for it to finish starting. Only the holder of the key whose public half is {@code publicKey} can drive it.
     */
    public void startPhone(long runId, Path publicKey, Consumer<String> log) throws SandboxFailed {
        log.accept("Starting the run's phone…");
        if (!docker("start phone", log, "run", "--detach", "--name", phone(runId), "--network", network(runId),
                "--network-alias", "phone", "--privileged",
                "--volume", "/dev/null:/system/xbin/su:ro",
                "--volume", publicKey + ":/data/misc/adb/adb_keys:ro",
                // A phone the size most people have today: 411 × 914 dp, like a Pixel.
                PHONE_IMAGE, "ro.debuggable=0", "ro.secure=1", "androidboot.redroid_width=1080",
                "androidboot.redroid_height=2400", "androidboot.redroid_dpi=420").ok()) {
            removePhone(runId);
            throw new EnvironmentFailed("The phone could not be started.");
        }
        long deadline = System.nanoTime() + limits.phoneBoot().toNanos();
        while (!booted(runId)) {
            if (System.nanoTime() > deadline) {
                removePhone(runId);
                throw new EnvironmentFailed("The phone did not finish starting within " + limits.phoneBoot().toSeconds() + " seconds.");
            }
            pause();
        }
        log.accept("The phone is up.");
    }

    /** What the run's phone shows now, as a PNG. Empty when it cannot say. */
    public java.util.Optional<byte[]> screen(long runId) {
        List<String> command = List.of(docker, "exec", phone(runId), "/system/bin/screencap", "-p");
        try {
            return Processes.bytes(command, colima.environment());
        } catch (IOException e) {
            return java.util.Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return java.util.Optional.empty();
        }
    }

    private boolean booted(long runId) throws SandboxFailed {
        Processes.Finished answer = docker("phone started?", line -> { },
                "exec", phone(runId), "/system/bin/getprop", "sys.boot_completed");
        return answer.ok() && answer.output().strip().equals("1");
    }

    private static void pause() throws SandboxFailed {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxFailed("Interrupted while the phone was starting.");
        }
    }

    private void removePhone(long runId) throws SandboxFailed {
        docker("remove phone", line -> { }, "rm", "--force", phone(runId));
    }

    /**
     * Removes what the run started beside the agent, then the run's network. Harmless for what is
     * already gone or was never started.
     */
    public void removeNetwork(long runId) {
        try {
            removePhone(runId);
            docker("remove network", line -> { }, "network", "rm", network(runId));
        } catch (SandboxFailed e) {
            // No docker to ask means no network to remove.
        }
    }

    /** Asks the run's container to stop, and kills it after ten seconds. Harmless if it is already gone. */
    public void stop(long runId) {
        try {
            docker("stop", line -> { }, "stop", "--time", "10", containerName(runId));
        } catch (SandboxFailed e) {
            // Nothing to stop with; the caller's own wait decides what happens next.
        }
    }

    private static String dockerfile() {
        try (InputStream dockerfile = DockerSandbox.class.getResourceAsStream("/agent-image/Dockerfile")) {
            return new String(dockerfile.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("The bundled Dockerfile could not be read", e);
        }
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("This Java has no SHA-256", e);
        }
    }

    static String containerName(long runId) {
        return "geschaeftsfuehrer-run-" + runId;
    }

    static String network(long runId) {
        return "geschaeftsfuehrer-run-" + runId;
    }

    static String phone(long runId) {
        return containerName(runId) + "-phone";
    }

    static List<String> runCommand(String docker, Job job) {
        List<String> command = new ArrayList<>(List.of(docker, "run", "--rm",
                "--name", containerName(job.runId()),
                "--network", network(job.runId()),
                "--volume", job.repo() + ":/repo",
                "--volume", job.input() + ":/geschaeftsfuehrer:ro",
                "--volume", job.skills() + ":/home/agent/.claude/skills:ro",
                "--volume", job.issues() + ":" + IssueDrafts.CONTAINER_PATH,
                "--env", "CLAUDE_CODE_OAUTH_TOKEN",
                "--env", "CLAUDE_CODE_DISABLE_BACKGROUND_TASKS=1",
                "--env", "BASH_DEFAULT_TIMEOUT_MS=1200000",
                "--env", "BASH_MAX_TIMEOUT_MS=3600000",
                "--env", "GIT_AUTHOR_NAME=" + job.authorName(),
                "--env", "GIT_AUTHOR_EMAIL=" + job.authorEmail(),
                "--env", "GIT_COMMITTER_NAME=" + job.authorName(),
                "--env", "GIT_COMMITTER_EMAIL=" + job.authorEmail()));
        if (job.model() != null) {
            // As a variable, not a flag in the shell line below, so its value can never become a command.
            command.addAll(List.of("--env", "ANTHROPIC_MODEL=" + job.model()));
        }
        if (job.phone()) {
            // adb sends these commands to the run's phone, and signs in with the run's key, which sits in the input.
            command.addAll(List.of("--env", "ANDROID_SERIAL=phone:5555", "--env", "ADB_VENDOR_KEYS=/geschaeftsfuehrer/" + AdbKey.PRIVATE));
        }
        if (job.screenshots() != null) {
            command.addAll(List.of("--volume", job.screenshots() + ":" + SCREENSHOTS));
        }
        if (job.database() != null) {
            command.addAll(List.of("--env", "SUPABASE_URL=" + job.database().url(),
                    "--env", "SUPABASE_ANON_KEY=" + job.database().anonKey(),
                    "--env", "SUPABASE_DB_URL=" + job.database().databaseUrl()));
        }
        if (job.conversation() != null) {
            command.addAll(List.of("--volume", job.conversation().directory() + ":/home/agent/.claude/projects"));
            if (job.conversation().resume() != null) {
                // As a variable for the same reason as the model.
                command.addAll(List.of("--env", "GESCHAEFTSFUEHRER_RESUME=" + job.conversation().resume()));
            }
        }
        command.addAll(List.of(job.image(), "sh", "-c", AGENT));
        return command;
    }

    private Processes.Finished docker(String step, Consumer<String> log, String... arguments) throws SandboxFailed {
        List<String> command = new ArrayList<>(List.of(docker));
        command.addAll(List.of(arguments));
        try {
            return Processes.run(command, colima.environment(), null, log);
        } catch (IOException e) {
            throw new SandboxFailed("Docker could not be started (" + step + "): " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxFailed("Docker was interrupted (" + step + ").");
        }
    }
}
