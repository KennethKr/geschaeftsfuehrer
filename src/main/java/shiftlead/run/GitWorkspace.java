package shiftlead.run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import shiftlead.github.RepoRef;
import shiftlead.github.TokenSource;

/**
 * Gets a repo into a run and the run's commits out again.
 *
 * <p>The agent works in {@code repo}, which the host must treat as untrusted afterwards: its
 * git config and hooks are the agent's. So the host never runs git inside it. Commits are
 * fetched out of it into {@code outbox}, a bare repo the host created, and pushed from there
 * to a URL the host chose.
 */
@Component
public class GitWorkspace {

    /** A run's clone, on its own branch, and where its commits are collected. */
    /**
     * @param baseBranch the branch the work will be merged into, and the pull request's target
     * @param base       the commit the run started from; commits after it are this run's
     * @param continued  whether {@code branch} already existed and holds earlier work
     */
    public record Checkout(Path repo, Path outbox, String branch, String baseBranch, String base,
            boolean continued) {}

    public static class GitFailed extends Exception {

        GitFailed(String message) {
            super(message);
        }
    }

    private final String gitUrl;
    private final TokenSource tokens;

    public GitWorkspace(@Value("${shiftlead.github.git-url}") String gitUrl, TokenSource tokens) {
        this.gitUrl = gitUrl;
        this.tokens = tokens;
    }

    /**
     * Clones the repo into {@code runDir/repo} on {@code branch}: continuing it if an earlier run
     * pushed it, otherwise starting it from {@code baseBranch}.
     */
    public Checkout checkOut(RepoRef repo, String baseBranch, String branch, Path runDir) throws GitFailed {
        Path clone = runDir.resolve("repo");
        boolean continued = remoteHas(repo, branch);
        git("clone", authentication(tokens.token()), null,
                "clone", "--quiet", "--branch", continued ? branch : baseBranch, url(repo), clone.toString());
        if (!continued) {
            git("checkout", Map.of(), clone, "checkout", "--quiet", "-b", branch);
        }
        String base = git("rev-parse", Map.of(), clone, "rev-parse", "HEAD").strip();
        return new Checkout(clone, runDir.resolve("outbox.git"), branch, baseBranch, base, continued);
    }

    private boolean remoteHas(RepoRef repo, String branch) throws GitFailed {
        Processes.Finished listed = run("ls-remote", authentication(tokens.token()), null,
                "ls-remote", "--exit-code", "--heads", url(repo), "refs/heads/" + branch);
        if (listed.exitCode() != 0 && listed.exitCode() != 2) { // 2: the remote answered, and has no such branch
            throw new GitFailed("git ls-remote failed: " + listed.output().strip());
        }
        return listed.ok();
    }

    /** Takes the agent's commits out of its clone. Answers how many there are. */
    public int collect(Checkout checkout) throws GitFailed {
        String ref = "refs/heads/" + checkout.branch();
        git("init", Map.of(), null, "init", "--quiet", "--bare", checkout.outbox().toString());
        git("fetch", Map.of(), checkout.outbox(),
                "fetch", "--quiet", "--no-tags", checkout.repo().toString(), "+HEAD:" + ref);
        return Integer.parseInt(git("rev-list", Map.of(), checkout.outbox(),
                "rev-list", "--count", checkout.base() + ".." + ref).strip());
    }

    /** Pushes the collected commits as a new branch. Never forces. */
    public void push(RepoRef repo, Checkout checkout) throws GitFailed {
        String ref = "refs/heads/" + checkout.branch();
        git("push", authentication(tokens.token()), checkout.outbox(), "push", "--quiet", url(repo), ref + ":" + ref);
    }

    /** The token as an HTTP header, handed to git through its environment so it never reaches a command line. */
    static Map<String, String> authentication(Optional<String> token) {
        if (token.isEmpty()) {
            return Map.of();
        }
        String basic = Base64.getEncoder()
                .encodeToString(("x-access-token:" + token.get()).getBytes(StandardCharsets.UTF_8));
        return Map.of(
                "GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http.extraHeader",
                "GIT_CONFIG_VALUE_0", "Authorization: Basic " + basic);
    }

    private String url(RepoRef repo) {
        return gitUrl + "/" + repo.owner() + "/" + repo.name() + ".git";
    }

    private static String git(String step, Map<String, String> extra, Path directory, String... arguments)
            throws GitFailed {
        Processes.Finished finished = run(step, extra, directory, arguments);
        if (!finished.ok()) {
            throw new GitFailed("git " + step + " failed: " + finished.output().strip());
        }
        return finished.output();
    }

    private static Processes.Finished run(String step, Map<String, String> extra, Path directory,
            String... arguments) throws GitFailed {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Map<String, String> environment = new HashMap<>(extra);
        // The developer's own git config (URL rewrites, signing, helpers) must not steer the daemon.
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_TERMINAL_PROMPT", "0");
        try {
            return Processes.run(command, environment, directory);
        } catch (IOException e) {
            throw new GitFailed("git " + step + " could not start: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitFailed("git " + step + " was interrupted");
        }
    }
}
