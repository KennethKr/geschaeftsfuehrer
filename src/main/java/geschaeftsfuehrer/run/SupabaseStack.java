package geschaeftsfuehrer.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A Supabase of the run's own, on the run's network, started from the repo by the Supabase CLI and
 * thrown away with the run. Its {@code config.toml} is the one on the default branch: an agent can
 * edit the file in its branch, and the file can read environment variables and files, so what the
 * agent changes only counts once a person has merged it. The CLI runs with an empty environment for
 * the same reason. Migrations, seed and functions are the run's own.
 */
public class SupabaseStack {

    /** Where the stack's services can be reached from the run's network, and the key the app uses. */
    public record Started(String url, String anonKey, String databaseUrl) {}

    /** What the stack does not need: the tools a person looks at, and what only production uses. */
    private static final String LEFT_OUT = "studio,mailpit,logflare,vector,imgproxy,supavisor,postgres-meta";
    private static final Pattern PORT = Pattern.compile("(?m)^(\\s*\\w*port)\\s*=\\s*\\d+");
    private static final Pattern PROJECT = Pattern.compile("(?m)^project_id\\s*=.*$");
    private static final Pattern ANON_KEY = Pattern.compile("(?m)^ANON_KEY=\"?([^\"\\s]+)\"?$");

    private final String supabase;
    private final String docker;
    private final Colima colima;

    public SupabaseStack(String supabase, String docker, Colima colima) {
        this.supabase = supabase;
        this.docker = docker;
        this.colima = colima;
    }

    /**
     * The default branch's config for run {@code runId}: a project name of the run's own, so its
     * containers do not meet another run's, and ports of its own in 30000 to 39999, away from the
     * person's own stacks.
     */
    static String config(String onDefaultBranch, long runId) {
        String named = PROJECT.matcher(onDefaultBranch).replaceAll(Matcher.quoteReplacement("project_id = \"" + project(runId) + "\""));
        Matcher port = PORT.matcher(named);
        StringBuilder rewritten = new StringBuilder();
        int next = 30000 + (int) (runId % 500) * 20;
        while (port.find()) {
            port.appendReplacement(rewritten, Matcher.quoteReplacement(port.group(1) + " = " + next++));
        }
        return port.appendTail(rewritten).toString();
    }

    /** Lays out the stack's project folder: the config, and the run's own migrations, seed and functions. */
    Path prepare(long runId, Path runDir, Path checkout, String configOnDefaultBranch) throws IOException {
        Path project = runDir.resolve("supabase-project").toAbsolutePath();
        Path folder = Files.createDirectories(project.resolve("supabase"));
        Files.writeString(folder.resolve("config.toml"), config(configOnDefaultBranch, runId));
        if (!Files.isDirectory(checkout.resolve("supabase"))) {
            return project;
        }
        try (Stream<Path> entries = Files.list(checkout.resolve("supabase"))) {
            for (Path entry : entries.filter(entry -> !entry.getFileName().toString().equals("config.toml")).toList()) {
                Files.createSymbolicLink(folder.resolve(entry.getFileName()), entry.toAbsolutePath());
            }
        }
        return project;
    }

    /** Starts the stack on the run's network and waits until it is up. */
    Started start(long runId, Path project, Consumer<String> log) throws DockerSandbox.SandboxFailed {
        log.accept("Starting the run's database…");
        if (!supabase(log, "start", "--workdir", project.toString(), "--network-id", DockerSandbox.network(runId),
                "--exclude", LEFT_OUT).ok()) {
            stop(project);
            throw new EnvironmentFailed("The database could not be started. The log above says why.");
        }
        Processes.Finished status = supabase(line -> { }, "status", "--workdir", project.toString(), "--output", "env");
        Matcher anonKey = ANON_KEY.matcher(status.output());
        if (!anonKey.find()) {
            stop(project);
            throw new EnvironmentFailed("The database started, but did not say its key.");
        }
        // By address, not by name: the phone does not use Docker's names, and the app is built with this.
        Processes.Finished address = run(List.of(docker, "inspect", "--format",
                "{{with index .NetworkSettings.Networks \"" + DockerSandbox.network(runId) + "\"}}{{.IPAddress}}{{end}}",
                "supabase_kong_" + project(runId)), colima.environment(), line -> { }, false);
        if (!address.ok() || address.output().isBlank()) {
            stop(project);
            throw new EnvironmentFailed("The database started, but its address could not be found.");
        }
        log.accept("The database is up.");
        return new Started("http://" + address.output().strip() + ":8000", anonKey.group(1),
                "postgresql://postgres:postgres@supabase_db_" + project(runId) + ":5432/postgres");
    }

    /** Stops the stack and throws its data away. Harmless when it is not running. */
    void stop(Path project) {
        try {
            supabase(line -> { }, "stop", "--workdir", project.toString(), "--no-backup");
        } catch (DockerSandbox.SandboxFailed e) {
            // No CLI to ask means no stack to stop.
        }
    }

    /** Where the CLI and docker are found: the daemon's own path, which holds no secrets. */
    static String path() {
        return System.getenv("PATH");
    }

    private static String project(long runId) {
        return "gf-run-" + runId;
    }

    private Processes.Finished supabase(Consumer<String> log, String... arguments) throws DockerSandbox.SandboxFailed {
        List<String> command = new java.util.ArrayList<>(List.of(supabase));
        command.addAll(List.of(arguments));
        Map<String, String> environment = new HashMap<>(colima.environment());
        environment.put("HOME", System.getProperty("user.home"));
        environment.put("PATH", path());
        return run(command, environment, log, true);
    }

    private static Processes.Finished run(List<String> command, Map<String, String> environment, Consumer<String> log,
            boolean isolated) throws DockerSandbox.SandboxFailed {
        try {
            return isolated ? Processes.isolated(command, environment, null, log) : Processes.run(command, environment, null, log);
        } catch (IOException e) {
            throw new EnvironmentFailed(command.get(0) + " could not be started: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EnvironmentFailed(command.get(0) + " was interrupted.");
        }
    }
}
