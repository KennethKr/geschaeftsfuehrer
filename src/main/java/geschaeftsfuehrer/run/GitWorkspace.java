package geschaeftsfuehrer.run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.secrets.TokenSource;

/**
 * Gets a repo into a run and the run's commits out again, with whichever token the run acts with.
 *
 * <p>The agent works in {@code repo}, which the host must treat as untrusted afterwards: its
 * git config and hooks are the agent's. So the host never runs git inside it. Commits are
 * fetched out of it into {@code outbox}, a bare repo the host created, and pushed from there
 * to a URL the host chose. The outbox is always named outright with {@code --git-dir}: git
 * refuses to discover a bare repo from the working directory when it is set to be strict.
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
    private final Path repos;
    /** One per kept copy, so two runs on a repo do not fetch into it at once. */
    private final Map<Path, Object> locks = new ConcurrentHashMap<>();

    public GitWorkspace(@Value("${geschaeftsfuehrer.github.git-url}") String gitUrl,
            @Value("${geschaeftsfuehrer.data-dir}") Path dataDir) {
        this.gitUrl = gitUrl;
        this.repos = dataDir.toAbsolutePath().normalize().resolve("repos");
    }

    /**
     * Clones the repo into {@code runDir/repo} on {@code branch}: continuing it if an earlier run
     * pushed it, otherwise starting it from {@code baseBranch}.
     *
     * <p>Fetching a whole repo from GitHub for every run is slow, so the daemon keeps a bare copy
     * of each repo, brings it up to date, and clones from that. The copy is the daemon's own: the
     * agent's clone shares no files with it, so nothing an agent does can reach a later run.
     */
    public Checkout checkOut(TokenSource tokens, RepoRef repo, String baseBranch, String branch, Path runDir)
            throws GitFailed {
        Path clone = runDir.resolve("repo");
        Path kept = kept(repo);
        boolean continued;
        synchronized (locks.computeIfAbsent(kept, copy -> new Object())) {
            refresh(tokens, repo, kept);
            continued = run("rev-parse", Map.of(), null,
                    "--git-dir=" + kept, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch).ok();
            git("clone", Map.of(), null, "clone", "--quiet", "--no-hardlinks",
                    "--branch", continued ? branch : baseBranch, kept.toString(), clone.toString());
        }
        // The clone should know GitHub as its origin, as it always has, not a folder on this machine.
        git("remote", Map.of(), clone, "remote", "set-url", "origin", url(repo));
        if (!continued) {
            git("checkout", Map.of(), clone, "checkout", "--quiet", "-b", branch);
        }
        String base = git("rev-parse", Map.of(), clone, "rev-parse", "HEAD").strip();
        return new Checkout(clone, runDir.resolve("outbox.git"), branch, baseBranch, base, continued);
    }

    private Path kept(RepoRef repo) throws GitFailed {
        Path kept = repos.resolve(repo.owner()).resolve(repo.name() + ".git").normalize();
        if (!kept.startsWith(repos)) {
            throw new GitFailed("git clone failed: " + repo.owner() + "/" + repo.name() + " is not a repo's name.");
        }
        return kept;
    }

    /** Makes the kept copy hold exactly the branches GitHub has now. A copy that is broken is started again. */
    private void refresh(TokenSource tokens, RepoRef repo, Path kept) throws GitFailed {
        String copy = "--git-dir=" + kept;
        if (!run("rev-parse", Map.of(), null, copy, "rev-parse", "--git-dir").ok()) {
            try {
                Folders.delete(kept);
            } catch (IOException e) {
                throw new GitFailed("git clone failed: could not clear " + kept + ": " + e.getMessage());
            }
            git("init", Map.of(), null, "init", "--quiet", "--bare", kept.toString());
        }
        git("fetch", authentication(tokens.token()), null,
                copy, "fetch", "--quiet", "--prune", "--no-tags", url(repo), "+refs/heads/*:refs/heads/*");
    }

    /**
     * A file as it is on a branch of the daemon's own copy of the repo, which no agent can change.
     * Empty when the branch has no such file. Call after a checkout, which brings the copy up to date.
     */
    public java.util.Optional<String> fileOn(RepoRef repo, String branch, String path) throws GitFailed {
        Path kept = kept(repo);
        synchronized (locks.computeIfAbsent(kept, copy -> new Object())) {
            Processes.Finished shown = run("show", Map.of(), null, "--git-dir=" + kept, "show", branch + ":" + path);
            return shown.ok() ? java.util.Optional.of(shown.output() + "\n") : java.util.Optional.empty();
        }
    }

    /** The branch screenshots go to, apart from any work. */
    public static final String SCREENSHOTS = "geschaeftsfuehrer/screenshots";

    /**
     * Puts screenshots on the repo's screenshot branch, under {@code run-<id>/}, and pushes it. The
     * branch holds only screenshots and never meets a work branch. Answers each file's path there.
     */
    public List<String> pushScreenshots(TokenSource tokens, RepoRef repo, long runId, List<Path> files,
            String authorName, String authorEmail) throws GitFailed {
        Path kept = kept(repo);
        String copy = "--git-dir=" + kept;
        String ref = "refs/heads/" + SCREENSHOTS;
        synchronized (locks.computeIfAbsent(kept, k -> new Object())) {
            refresh(tokens, repo, kept);
            Map<String, String> index = Map.of("GIT_INDEX_FILE", kept.resolve("screenshots.index").toString(),
                    "GIT_AUTHOR_NAME", authorName, "GIT_AUTHOR_EMAIL", authorEmail,
                    "GIT_COMMITTER_NAME", authorName, "GIT_COMMITTER_EMAIL", authorEmail);
            boolean exists = run("rev-parse", Map.of(), null, copy, "rev-parse", "--verify", "--quiet", ref).ok();
            gitWith("read-tree", index, copy, "read-tree", exists ? ref : "--empty");
            List<String> paths = new ArrayList<>();
            for (Path file : files) {
                String path = "run-" + runId + "/" + file.getFileName();
                String blob = git("hash-object", Map.of(), null, copy, "hash-object", "-w", file.toString()).strip();
                gitWith("update-index", index, copy, "update-index", "--add", "--cacheinfo", "100644," + blob + "," + path);
                paths.add(path);
            }
            String tree = gitWith("write-tree", index, copy, "write-tree").strip();
            List<String> commit = new ArrayList<>(List.of(copy, "commit-tree", tree, "-m", "Screenshots from run " + runId));
            if (exists) {
                commit.addAll(List.of("-p", ref));
            }
            String made = gitWith("commit-tree", index, commit.toArray(String[]::new)).strip();
            git("update-ref", Map.of(), null, copy, "update-ref", ref, made);
            git("push", authentication(tokens.token()), null, copy, "push", "--quiet", url(repo), ref + ":" + ref);
            return paths;
        }
    }

    /** Takes the agent's commits out of its clone. Answers how many there are. */
    public int collect(Checkout checkout) throws GitFailed {
        String ref = "refs/heads/" + checkout.branch();
        git("init", Map.of(), null, "init", "--quiet", "--bare", checkout.outbox().toString());
        String outbox = "--git-dir=" + checkout.outbox();
        git("fetch", Map.of(), null,
                outbox, "fetch", "--quiet", "--no-tags", checkout.repo().toString(), "+HEAD:" + ref);
        return Integer.parseInt(git("rev-list", Map.of(), null,
                outbox, "rev-list", "--count", checkout.base() + ".." + ref).strip());
    }

    /** Pushes the collected commits as a new branch. Never forces. */
    public void push(TokenSource tokens, RepoRef repo, Checkout checkout) throws GitFailed {
        String ref = "refs/heads/" + checkout.branch();
        git("push", authentication(tokens.token()), null,
                "--git-dir=" + checkout.outbox(), "push", "--quiet", url(repo), ref + ":" + ref);
    }

    /** The token as an HTTP header, handed to git through its environment so it never reaches a command line. */
    static Map<String, String> authentication(Optional<String> token) {
        if (token.isEmpty()) {
            return Map.of();
        }
        String basic = Base64.getEncoder()
                .encodeToString(("x-access-token:" + token.get()).getBytes(StandardCharsets.UTF_8));
        return Map.of("http.extraHeader", "Authorization: Basic " + basic);
    }

    /**
     * The environment every git command of the daemon runs in: its own settings and nothing else.
     * The developer's git config (URL rewrites, signing, helpers) must not steer the daemon, and
     * git must behave the same on every machine. Bare repos are only used when named outright,
     * the strict setting newer gits default to.
     */
    static Map<String, String> environment(Map<String, String> settings) {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("safe.bareRepository", "explicit");
        all.putAll(settings);
        Map<String, String> environment = new HashMap<>();
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_TERMINAL_PROMPT", "0");
        environment.put("GIT_CONFIG_COUNT", Integer.toString(all.size()));
        int index = 0;
        for (Map.Entry<String, String> setting : all.entrySet()) {
            environment.put("GIT_CONFIG_KEY_" + index, setting.getKey());
            environment.put("GIT_CONFIG_VALUE_" + index, setting.getValue());
            index++;
        }
        return environment;
    }

    private String url(RepoRef repo) {
        return gitUrl + "/" + repo.owner() + "/" + repo.name() + ".git";
    }

    private static String git(String step, Map<String, String> extra, Path directory, String... arguments)
            throws GitFailed {
        return checked(step, run(step, extra, Map.of(), directory, arguments));
    }

    /** Runs git with variables of its own, such as which index to use. */
    private static String gitWith(String step, Map<String, String> variables, String... arguments) throws GitFailed {
        return checked(step, run(step, Map.of(), variables, null, arguments));
    }

    private static String checked(String step, Processes.Finished finished) throws GitFailed {
        if (!finished.ok()) {
            throw new GitFailed("git " + step + " failed: " + finished.output().strip());
        }
        return finished.output();
    }

    private static Processes.Finished run(String step, Map<String, String> extra, Path directory,
            String... arguments) throws GitFailed {
        return run(step, extra, Map.of(), directory, arguments);
    }

    private static Processes.Finished run(String step, Map<String, String> extra, Map<String, String> variables,
            Path directory, String... arguments) throws GitFailed {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Map<String, String> environment = new HashMap<>(environment(extra));
        environment.putAll(variables);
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
