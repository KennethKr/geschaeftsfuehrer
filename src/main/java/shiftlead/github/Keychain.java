package shiftlead.github;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Reads secrets from the macOS login keychain. */
public final class Keychain {

    /** The keychain service name the GitHub token is stored under. */
    public static final String GITHUB_SERVICE = "shiftlead-github";

    /** How to store the token without it touching a command line or a file. */
    public static final String STORE_GITHUB_TOKEN =
            "security add-generic-password -U -s " + GITHUB_SERVICE + " -a \"$USER\" -w";

    /** The keychain service name the Claude token is stored under. */
    public static final String CLAUDE_SERVICE = "shiftlead-claude";

    /** How to create and store the Claude token. */
    public static final String STORE_CLAUDE_TOKEN = "claude setup-token, then "
            + "security add-generic-password -U -s " + CLAUDE_SERVICE + " -a \"$USER\" -w";

    private Keychain() {}

    public static Optional<String> read(String service) {
        return output("security", "find-generic-password", "-s", service, "-w");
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
