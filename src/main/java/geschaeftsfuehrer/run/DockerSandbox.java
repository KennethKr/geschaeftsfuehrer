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

    /** The name a repo's own image builds on: {@code FROM geschaeftsfuehrer-agent:latest}. */
    static final String LATEST_IMAGE = "geschaeftsfuehrer-agent:latest";

    /**
     * The default image, tagged with a hash of the bundled Dockerfile. A Geschäftsführer with a
     * changed Dockerfile therefore looks for an image that does not exist yet, and builds it.
     */
    public static final String DEFAULT_IMAGE = "geschaeftsfuehrer-agent:" + dockerfileHash();
    static final String NETWORK = "geschaeftsfuehrer-sandbox";
    private static final String BRIDGE = "geschaeftsfuehrer-br0";
    private static final String SUBNET = "192.168.219.0/24";

    /** Drops traffic from sandbox containers to private ranges. Docker Desktop forgets it on restart. */
    static final String FIREWALL = String.join("\n",
            "apk add --no-cache iptables >/dev/null",
            "iptables -N GESCHAEFTSFUEHRER-SANDBOX 2>/dev/null || iptables -F GESCHAEFTSFUEHRER-SANDBOX",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d " + SUBNET + " -j RETURN",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 10.0.0.0/8 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 172.16.0.0/12 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 192.168.0.0/16 -j DROP",
            "iptables -A GESCHAEFTSFUEHRER-SANDBOX -d 169.254.0.0/16 -j DROP",
            "iptables -C DOCKER-USER -i " + BRIDGE + " -j GESCHAEFTSFUEHRER-SANDBOX 2>/dev/null"
                    + " || iptables -I DOCKER-USER -i " + BRIDGE + " -j GESCHAEFTSFUEHRER-SANDBOX");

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
     * issue drafts, the model to run on (null leaves that to the CLI), and whose name its commits carry.
     */
    public record Job(long runId, String image, Path repo, Path input, Path skills, Path issues, String model,
            String authorName, String authorEmail, Conversation conversation) {}

    /**
     * A conversation the agent's session is kept in, so a later run can continue it.
     *
     * @param resume the session to continue, or null to start one
     */
    public record Conversation(Path directory, String resume) {}

    public record Limits(Duration total, Duration silence) {}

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

    public DockerSandbox(String docker, Path dataDir, TokenSource claudeToken, Limits limits) {
        this.docker = docker;
        this.dataDir = dataDir;
        this.claudeToken = claudeToken;
        this.limits = limits;
    }

    /** Makes sure the image exists, building the default one from the bundled Dockerfile if needed. */
    public void ensureImage(String image, Consumer<String> log) throws SandboxFailed {
        if (docker("inspect image", line -> { }, "image", "inspect", image).ok()) {
            return;
        }
        if (!DEFAULT_IMAGE.equals(image)) {
            throw new SandboxFailed("Image " + image + " was not found. Build it before running.");
        }
        log.accept("Building " + image + " (first run only)…");
        Path context = dataDir.resolve("agent-image");
        try (InputStream dockerfile = DockerSandbox.class.getResourceAsStream("/agent-image/Dockerfile")) {
            Files.createDirectories(context);
            Files.copy(dockerfile, context.resolve("Dockerfile"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!docker("build", log, "build", "--tag", image, "--tag", LATEST_IMAGE, context.toString()).ok()) {
            throw new SandboxFailed("Building " + image + " failed.");
        }
    }

    /** Makes sure the sandbox network exists and its firewall rules are in place. Call before every run. */
    public void ensureNetwork(Consumer<String> log) throws SandboxFailed {
        if (!docker("inspect network", line -> { }, "network", "inspect", NETWORK).ok()) {
            log.accept("Creating the sandbox network…");
            if (!docker("create network", log, "network", "create", NETWORK, "--driver", "bridge",
                    "--subnet", SUBNET, "--opt", "com.docker.network.bridge.name=" + BRIDGE).ok()) {
                throw new SandboxFailed("Creating the sandbox network failed.");
            }
        }
        if (!docker("firewall", log, "run", "--rm", "--network", "host", "--privileged", "--cap-add", "NET_ADMIN",
                "alpine:3", "sh", "-ec", FIREWALL).ok()) {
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
            container = Processes.start(runCommand(docker, job), Map.of("CLAUDE_CODE_OAUTH_TOKEN", token), null);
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

    /** Asks the run's container to stop, and kills it after ten seconds. Harmless if it is already gone. */
    public void stop(long runId) {
        try {
            docker("stop", line -> { }, "stop", "--time", "10", containerName(runId));
        } catch (SandboxFailed e) {
            // Nothing to stop with; the caller's own wait decides what happens next.
        }
    }

    private static String dockerfileHash() {
        try (InputStream dockerfile = DockerSandbox.class.getResourceAsStream("/agent-image/Dockerfile")) {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(dockerfile.readAllBytes());
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("The bundled Dockerfile could not be read", e);
        }
    }

    static String containerName(long runId) {
        return "geschaeftsfuehrer-run-" + runId;
    }

    static List<String> runCommand(String docker, Job job) {
        List<String> command = new ArrayList<>(List.of(docker, "run", "--rm",
                "--name", containerName(job.runId()),
                "--network", NETWORK,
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
            return Processes.run(command, Map.of(), null, log);
        } catch (IOException e) {
            throw new SandboxFailed("Docker could not be started (" + step + "): " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxFailed("Docker was interrupted (" + step + ").");
        }
    }
}
