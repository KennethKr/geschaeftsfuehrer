package geschaeftsfuehrer.secrets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Reads secrets from the macOS login keychain. */
public final class Keychain {

    /** The keychain service name the GitHub token is stored under. */
    public static final String GITHUB_SERVICE = "geschaeftsfuehrer-github";

    /** How to store the token without it touching a command line or a file. */
    public static final String STORE_GITHUB_TOKEN =
            "security add-generic-password -U -s " + GITHUB_SERVICE + " -a \"$USER\" -w";

    /** The keychain service name the Claude token is stored under. */
    public static final String CLAUDE_SERVICE = "geschaeftsfuehrer-claude";

    /** How to create and store the Claude token. */
    public static final String STORE_CLAUDE_TOKEN = "claude setup-token, then "
            + "security add-generic-password -U -s " + CLAUDE_SERVICE + " -a \"$USER\" -w";

    private Keychain() {}

    public static Optional<String> read(String service) {
        return output("security", "find-generic-password", "-s", service, "-w");
    }

    /**
     * Stores a secret under a service name, replacing what was there. The secret is fed to the
     * keychain tool on its input, so it never appears on a command line. It must not contain
     * spaces or quotes; encode it first if it might.
     */
    public static boolean store(String service, String secret) {
        return feed("add-generic-password -U -s " + service + " -a geschaeftsfuehrer -w " + secret + "\n", "security", "-i");
    }

    /** Runs a command with {@code input} on its standard input, and says whether it succeeded. */
    static boolean feed(String input, String... command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try (var stdin = process.getOutputStream()) {
                stdin.write(input.getBytes(StandardCharsets.UTF_8));
            }
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException e) {
            return false; // no such command, e.g. `security` off macOS
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** What the command printed, if it succeeded and printed anything. */
    static Optional<String> output(String... command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            String secret = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            boolean found = process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0 && !secret.isEmpty();
            return found ? Optional.of(secret) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty(); // no such command, e.g. `security` off macOS
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
