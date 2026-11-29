package shiftlead.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import shiftlead.github.GitHubClient;
import shiftlead.github.GitHubRepo;
import shiftlead.github.GitHubResult;
import shiftlead.github.IssueComment;
import shiftlead.github.PullRequestDraft;
import shiftlead.run.DockerSandbox.Exit;
import shiftlead.run.DockerSandbox.Job;
import shiftlead.run.DockerSandbox.Limits;
import shiftlead.run.DockerSandbox.SandboxFailed;
import shiftlead.run.GitWorkspace.Checkout;
import shiftlead.run.GitWorkspace.GitFailed;

/**
 * Drives a run from start to finish: read the issue, clone the repo, run the agent in its
 * sandbox, and only if the agent succeeded, push its commits, open a pull request and comment.
 * The agent never holds GitHub credentials; everything that reaches GitHub goes through here.
 */
@Service
public class RunService {

    private static final Logger LOG = LoggerFactory.getLogger(RunService.class);

    /** Marks Shiftlead's own comments, so the poller can ignore them and never answer itself. */
    public static final String COMMENT_MARKER = "<!-- shiftlead:run:%d -->";

    /** A run ends early with this when a step cannot go on. The message is what the person is told. */
    private static final class RunFailed extends Exception {

        RunFailed(String message) {
            super(message);
        }
    }

    private final RunStore store;
    private final RunLog log;
    private final GitHubClient github;
    private final GitWorkspace git;
    private final DockerSandbox sandbox;
    private final Limits limits;
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<Long, AtomicBoolean> stopRequests = new ConcurrentHashMap<>();

    RunService(RunStore store, RunLog log, GitHubClient github, GitWorkspace git, DockerSandbox sandbox,
            Limits limits) {
        this.store = store;
        this.log = log;
        this.github = github;
        this.git = git;
        this.sandbox = sandbox;
        this.limits = limits;
    }

    /** Starts a run, or answers the one already active on that issue. */
    public Run start(RunRequest request) {
        Run run = store.startOrJoin(request.record());
        if (stopRequests.putIfAbsent(run.id(), new AtomicBoolean()) == null) {
            log.open(run.id());
            runs.submit(() -> carryOut(run.id(), request));
        }
        return run;
    }

    /** Asks a running run to stop. Nothing it did reaches GitHub. */
    public void requestStop(long runId) {
        AtomicBoolean stop = stopRequests.get(runId);
        if (stop != null) {
            stop.set(true);
        }
    }

    /** Runs left "running" by a Shiftlead that went away are closed, and their containers stopped. */
    @EventListener(ApplicationReadyEvent.class)
    public void closeInterruptedRuns() {
        for (long runId : store.running()) {
            if (!stopRequests.containsKey(runId)) {
                sandbox.stop(runId);
                store.finish(runId, RunStatus.INTERRUPTED,
                        "Shiftlead restarted while this run was in progress. Nothing was sent to GitHub.", null);
            }
        }
    }

    private void carryOut(long runId, RunRequest request) {
        RunStatus status = RunStatus.FAILED;
        String detail = null;
        String result = null;
        try {
            log.append(runId, "Run " + runId + ": " + request.skillName() + " on "
                    + request.repo().owner() + "/" + request.repo().name() + "#" + request.issue().number());
            Checkout checkout = prepare(runId, request);
            AtomicReference<AgentEvent.Outcome> outcome = new AtomicReference<>();
            Exit exit = sandbox.run(job(runId, request, checkout), line -> {
                log.raw(runId, line);
                AgentEvent event = AgentEvents.read(line);
                event.lines().forEach(entry -> log.append(runId, entry));
                event.outcome().ifPresent(outcome::set);
            }, stopRequests.get(runId)::get);
            Verdict verdict = Verdict.of(exit, Optional.ofNullable(outcome.get()), limits);
            status = verdict.status();
            detail = verdict.detail();
            if (status == RunStatus.SUCCEEDED) {
                result = outcome.get().text().isBlank()
                        ? "The agent finished without a closing message."
                        : outcome.get().text().strip();
                deliver(runId, request, checkout, result);
            }
        } catch (RunFailed | GitFailed | SandboxFailed e) {
            status = RunStatus.FAILED;
            detail = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            status = RunStatus.INTERRUPTED;
            detail = "Shiftlead shut down while this run was in progress.";
        } catch (RuntimeException e) {
            LOG.error("Run {} failed unexpectedly", runId, e);
            status = RunStatus.FAILED;
            detail = "Unexpected error: " + e;
        } finally {
            log.append(runId, status.label() + "." + (detail == null ? "" : " " + detail));
            store.finish(runId, status, detail, result);
            stopRequests.remove(runId);
            log.close(runId);
        }
    }

    /** Everything up to the moment the container can start. */
    private Checkout prepare(long runId, RunRequest request)
            throws RunFailed, GitFailed, SandboxFailed, InterruptedException {
        Path directory = log.directory(runId);
        log.append(runId, "Reading the issue and its comments…");
        List<IssueComment> comments = answer(github.listComments(request.repo(), request.issue().number()),
                "Could not read the issue's comments");
        GitHubRepo repo = answer(github.getRepo(request.repo()), "Could not read the repo");

        String branch = "shiftlead/issue-" + request.issue().number() + "-run-" + runId;
        store.branch(runId, branch);
        log.append(runId, "Cloning " + repo.defaultBranch() + " onto " + branch + "…");
        Checkout checkout = git.checkOut(request.repo(), repo.defaultBranch(), branch, directory);

        try {
            Files.writeString(Files.createDirectories(directory.resolve("input")).resolve("prompt.md"),
                    RunPrompt.of(request.skillName(), request.repo(), branch, request.issue(), comments,
                            RunPrompt.boundary()));
            SkillFile.write(directory.resolve("skills"), request.skillName(), request.skillDescription(),
                    request.skillInstructions());
        } catch (IOException e) {
            throw new RunFailed("Could not write the run's input: " + e.getMessage());
        }

        sandbox.ensureImage(request.image(), entry -> log.append(runId, entry));
        sandbox.ensureNetwork(entry -> log.append(runId, entry));
        log.append(runId, "Starting the agent in " + request.image() + "…");
        return checkout;
    }

    private Job job(long runId, RunRequest request, Checkout checkout) {
        Path directory = log.directory(runId);
        return new Job(runId, request.image(), checkout.repo(), directory.resolve("input"),
                directory.resolve("skills"));
    }

    /** Sends a successful run's work to GitHub: its commits as a pull request, its closing message as a comment. */
    private void deliver(long runId, RunRequest request, Checkout checkout, String result)
            throws RunFailed, GitFailed {
        int number = request.issue().number();
        String pullRequest = null;
        int commits = git.collect(checkout);
        if (commits > 0) {
            log.append(runId, "Pushing " + commits + " commit(s) on " + checkout.branch() + "…");
            git.push(request.repo(), checkout);
            pullRequest = answer(github.createPullRequest(request.repo(), new PullRequestDraft(
                            request.issue().title(), checkout.branch(), checkout.baseBranch(), result + "\n\nRefs #" + number)),
                    "Pushed " + checkout.branch() + " but could not open the pull request");
            log.append(runId, "Opened " + pullRequest);
        }
        String comment = answer(github.createComment(request.repo(), number, result
                        + (pullRequest == null ? "" : "\n\nPull request: " + pullRequest)
                        + "\n\n" + COMMENT_MARKER.formatted(runId)),
                "Could not comment on the issue");
        log.append(runId, "Commented: " + comment);
        store.delivered(runId, comment, pullRequest);
    }

    private static <T> T answer(GitHubResult<T> result, String whatFailed) throws RunFailed {
        return switch (result) {
            case GitHubResult.Ok<T> ok -> ok.value();
            case GitHubResult.Failed<T> failed -> throw new RunFailed(whatFailed + ". " + failed.failure().message());
        };
    }
}
