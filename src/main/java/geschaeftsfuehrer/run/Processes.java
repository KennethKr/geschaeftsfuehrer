package geschaeftsfuehrer.run;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Runs host commands. Secrets go in {@code environment}, never in {@code command}. */
public final class Processes {

    /** How a command ended, with everything it printed. */
    record Finished(int exitCode, String output) {

        boolean ok() {
            return exitCode == 0;
        }
    }

    private Processes() {}

    static Process start(List<String> command, Map<String, String> environment, Path directory) throws IOException {
        return start(command, environment, directory, false);
    }

    private static Process start(List<String> command, Map<String, String> environment, Path directory,
            boolean isolated) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (isolated) {
            builder.environment().clear();
        }
        builder.environment().putAll(environment);
        if (directory != null) {
            builder.directory(directory.toFile());
        }
        Process process = builder.start();
        process.getOutputStream().close();
        return process;
    }

    /** Runs to the end, handing each printed line to {@code onLine} as it appears. */
    static Finished run(List<String> command, Map<String, String> environment, Path directory,
            Consumer<String> onLine) throws IOException, InterruptedException {
        return run(start(command, environment, directory), onLine);
    }

    /** Runs with {@code environment} and nothing else of this process's environment. */
    static Finished isolated(List<String> command, Map<String, String> environment, Path directory,
            Consumer<String> onLine) throws IOException, InterruptedException {
        return run(start(command, environment, directory, true), onLine);
    }

    private static Finished run(Process process, Consumer<String> onLine) throws IOException, InterruptedException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader output = reader(process)) {
            for (String line = output.readLine(); line != null; line = output.readLine()) {
                lines.add(line);
                onLine.accept(line);
            }
        }
        return new Finished(process.waitFor(), String.join("\n", lines));
    }

    static Finished run(List<String> command, Map<String, String> environment, Path directory)
            throws IOException, InterruptedException {
        return run(command, environment, directory, line -> { });
    }

    /** Runs to the end and answers everything it printed as bytes, or nothing when it failed. */
    static java.util.Optional<byte[]> bytes(List<String> command, Map<String, String> environment)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(environment);
        Process process = builder.start();
        process.getOutputStream().close();
        byte[] output = process.getInputStream().readAllBytes();
        return process.waitFor() == 0 ? java.util.Optional.of(output) : java.util.Optional.empty();
    }

    static BufferedReader reader(Process process) {
        return new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }
}
