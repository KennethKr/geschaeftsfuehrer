package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Real git against throwaway repos on disk, standing in for GitHub's git side. */
public final class TestGit {

    private TestGit() {}

    /** Creates {@code <root>/<owner>/<name>.git} with one commit on {@code branch}. Answers a file:// base URL. */
    public static String remote(Path root, String owner, String name, String branch) {
        try {
            Path work = Files.createDirectories(root.resolve("seed-" + name));
            git(work, "init", "--quiet", "-b", branch);
            Files.writeString(work.resolve("README.md"), "# " + name + "\n");
            commit(work, "Initial commit");
            Path bare = Files.createDirectories(root.resolve(owner)).resolve(name + ".git");
            git(root, "clone", "--quiet", "--bare", work.toString(), bare.toString());
            return root.toUri().toString().replaceAll("/$", "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Deletes every branch under {@code refs/heads/<prefix>} in a bare repo. */
    public static void deleteBranches(Path bare, String prefix) {
        for (String ref : git(bare, "for-each-ref", "--format=%(refname)", "refs/heads/" + prefix).lines().toList()) {
            git(bare, "update-ref", "-d", ref);
        }
    }

    /** Commits everything in {@code repo}, the way an agent in the sandbox would. */
    public static void commit(Path repo, String message) {
        git(repo, "add", "--all");
        git(repo, "-c", "user.name=Agent", "-c", "user.email=agent@example.com", "-c", "commit.gpgsign=false",
                "commit", "--quiet", "-m", message);
    }

    public static String git(Path directory, String... arguments) {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        try {
            Processes.Finished finished = Processes.run(command,
                    Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"), directory);
            if (!finished.ok()) {
                throw new IllegalStateException(String.join(" ", command) + ": " + finished.output());
            }
            return finished.output().strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
