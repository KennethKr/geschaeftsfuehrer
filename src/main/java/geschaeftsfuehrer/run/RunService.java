package geschaeftsfuehrer.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.Raised;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.model.FiledIssue;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.github.model.Issue;
import geschaeftsfuehrer.github.model.IssueComment;
import geschaeftsfuehrer.github.model.IssueDraft;
import geschaeftsfuehrer.github.model.PullRequestDraft;
import geschaeftsfuehrer.run.DockerSandbox.Exit;
import geschaeftsfuehrer.run.DockerSandbox.Job;
import geschaeftsfuehrer.run.DockerSandbox.Limits;
import geschaeftsfuehrer.run.DockerSandbox.SandboxFailed;
import geschaeftsfuehrer.run.GitWorkspace.Checkout;
import geschaeftsfuehrer.run.GitWorkspace.GitFailed;
import geschaeftsfuehrer.run.RunPrompt.Workspace;
import geschaeftsfuehrer.run.RunRequest.Target;

/**
 * Drives a run from start to finish: clone the repo, run the agent in its sandbox, and only if
 * the agent succeeded, push its commits, open or update a pull request, comment on the issue
 * and file the issues it wants raised. The agent never holds GitHub credentials; everything
 * that reaches GitHub goes through here.
 */
@Service
public class RunService {

    private static final Logger LOG = LoggerFactory.getLogger(RunService.class);

    /** Marks what Geschäftsführer writes on GitHub, so the poller can ignore it and never answer itself. */
    public static final String COMMENT_MARKER = "<!-- geschaeftsfuehrer:run:%d -->";

    /** How every such marker begins, whichever run wrote it. */
    public static final String COMMENT_MARKER_START = "<!-- geschaeftsfuehrer:run:";

    /** On every issue Geschäftsführer files. */
    public static final String LABEL = "geschaeftsfuehrer";

    /** GitHub's limit on a label's length. */
    private static final int MAX_LABEL = 50;

    /** A run ends early with this when a step cannot go on. The message is what the person is told. */
    private static final class RunFailed extends Exception {

        RunFailed(String message) {
            super(message);
        }
    }

    /**
     * What a run on an issue starts from.
     *
     * @param image         the container image the agent runs in
     * @param fresh        the prompt for an agent that knows nothing yet
     * @param conversation  the conversation this run takes part in, or null for an agent that does not remember
     * @param latestComment the newest comment on the issue that is not Geschäftsführer's own; 0 when there is none
     */
    private static final String SUPABASE_CONFIG = "supabase/config.toml";

    private record Prepared(Checkout checkout, String image, String fresh, Talk conversation, long latestComment,
            AppEnvironment environment, SupabaseStack.Started database) {

        Prepared with(SupabaseStack.Started started) {
            return new Prepared(checkout, image, fresh, conversation, latestComment, environment, started);
        }
    }

    /**
     * A remembering agent's conversation on the issue, as this run found it.
     *
     * @param resume    the session to continue, or null when this run starts it
     * @param readTo    when the newest comment the agent will have been shown was written
     * @param issueText a fingerprint of the issue as this run shows it
     */
    private record Talk(SessionStore.Session session, Path directory, String resume, String readTo, String issueText) {}

    /** How the agent's part of a run went. */
    private record Attempt(Verdict verdict, AgentEvent.Outcome outcome, String session, boolean worked) {}

    private final RunStore store;
    private final SessionStore sessions;
    private final RunLog log;
    private final GitWorkspace git;
    private final SupabaseStack stack;
    private final DockerSandbox sandbox;
    private final Limits limits;
    private final int maxIssues;
    private final List<RunListener> listeners;
    private final Environment environment;
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<Long, AtomicBoolean> stopRequests = new ConcurrentHashMap<>();
    /** What each running run has beside its agent, for whoever wants to show it. */
    private final Map<Long, Around> around = new ConcurrentHashMap<>();

    /** What a run has beside its agent: a phone, a database. */
    public record Around(boolean phone, boolean database) {

        public static final Around NOTHING = new Around(false, false);
    }

    /** What the run has beside its agent now; nothing once it has ended. */
    public Around around(long runId) {
        return around.getOrDefault(runId, Around.NOTHING);
    }

    /** What the run's phone shows now. Empty when the run has no phone, or it cannot say. */
    public Optional<byte[]> phoneScreen(long runId) {
        return around(runId).phone() ? sandbox.screen(runId) : Optional.empty();
    }

    RunService(RunStore store, SessionStore sessions, RunLog log, GitWorkspace git, DockerSandbox sandbox,
            SupabaseStack stack, Limits limits, @Value("${geschaeftsfuehrer.runs.max-issues}") int maxIssues,
            List<RunListener> listeners, Environment environment) {
        this.stack = stack;
        this.store = store;
        this.sessions = sessions;
        this.log = log;
        this.git = git;
        this.sandbox = sandbox;
        this.limits = limits;
        this.maxIssues = maxIssues;
        this.listeners = listeners;
        this.environment = environment;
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

    /** Runs left "running" by a Geschäftsführer that went away are closed, and their containers stopped. */
    @EventListener(ApplicationReadyEvent.class)
    public void closeInterruptedRuns() {
        for (long runId : store.running()) {
            if (!stopRequests.containsKey(runId)) {
                sandbox.stop(runId);
                tearDown(runId);
                store.finish(runId, RunStatus.INTERRUPTED,
                        "Geschäftsführer restarted while this run was in progress. Nothing was sent to GitHub.", null);
            }
        }
    }

    private void carryOut(long runId, RunRequest request) {
        RunStatus status = RunStatus.FAILED;
        String detail = null;
        String result = null;
        boolean environmentFailed = false;
        try {
            log.append(runId, "Run " + runId + ": " + request.skillName() + " on " + describe(request)
                    + ", as " + request.access().actingAs());
            Prepared prepared = prepare(runId, request);
            Attempt attempt;
            try {
                attempt = converse(runId, request, surround(runId, prepared));
            } finally {
                tearDown(runId);
            }
            status = attempt.verdict().status();
            detail = attempt.verdict().detail();
            if (status == RunStatus.SUCCEEDED) {
                result = attempt.outcome().text().isBlank()
                        ? "The agent finished without a closing message."
                        : attempt.outcome().text().strip();
                deliver(runId, request, prepared, result);
            }
        } catch (EnvironmentFailed e) {
            status = RunStatus.FAILED;
            detail = e.getMessage() + " The run's own environment would not start, which is not held against the agent.";
            environmentFailed = true;
        } catch (RunFailed | GitFailed | SandboxFailed e) {
            status = RunStatus.FAILED;
            detail = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            status = RunStatus.INTERRUPTED;
            detail = "Geschäftsführer shut down while this run was in progress.";
        } catch (RuntimeException e) {
            LOG.error("Run {} failed unexpectedly", runId, e);
            status = RunStatus.FAILED;
            detail = "Unexpected error: " + e;
        } finally {
            log.append(runId, status.label() + "." + (detail == null ? "" : " " + detail));
            store.finish(runId, status, detail, result, environmentFailed);
            stopRequests.remove(runId);
            log.close(runId);
            store.run(runId).ifPresent(this::tellListeners);
        }
    }

    /**
     * Runs the agent, in its conversation if it has one. A conversation that cannot be continued,
     * because its session is gone or the agent failed before doing anything, is started afresh
     * at once: the issue's thread holds what was decided.
     */
    private Attempt converse(long runId, RunRequest request, Prepared prepared)
            throws RunFailed, SandboxFailed, InterruptedException {
        Talk talk = prepared.conversation();
        if (talk == null) {
            return attempt(runId, request, prepared, null);
        }
        store.memory(runId, talk.resume() == null
                ? "Started a new conversation."
                : "Continued the conversation from run " + talk.session().lastRunId() + ".");
        Attempt attempt = attempt(runId, request, prepared, talk);
        if (talk.resume() != null && attempt.verdict().status() == RunStatus.FAILED && !attempt.worked()) {
            log.append(runId, "The earlier conversation could not be continued. Starting a new one.");
            sessions.forget(talk.session().id());
            talk = open(request, talk.readTo(), talk.issueText());
            write(runId, prepared.fresh());
            store.memory(runId, "Started a new conversation: the earlier one could not be continued.");
            attempt = attempt(runId, request, prepared, talk);
        }
        if (attempt.session() != null) {
            sessions.keep(talk.session().id(), attempt.session(), talk.readTo(), talk.issueText(), runId);
        } else if (talk.resume() == null) {
            sessions.forget(talk.session().id()); // nothing was started that could be continued
        }
        return attempt;
    }

    /** One go of the agent in its sandbox. */
    private Attempt attempt(long runId, RunRequest request, Prepared prepared, Talk talk)
            throws SandboxFailed, InterruptedException {
        AtomicReference<AgentEvent.Outcome> outcome = new AtomicReference<>();
        AtomicReference<String> session = new AtomicReference<>();
        AtomicBoolean worked = new AtomicBoolean();
        Exit exit = sandbox.run(job(runId, request, prepared, talk), line -> {
            log.raw(runId, line);
            AgentEvent event = AgentEvents.read(line);
            event.lines().forEach(entry -> log.append(runId, entry));
            event.outcome().ifPresent(outcome::set);
            event.session().ifPresent(session::set);
            if (event.worked()) {
                worked.set(true);
            }
        }, stopRequests.get(runId)::get);
        return new Attempt(Verdict.of(exit, Optional.ofNullable(outcome.get()), limits), outcome.get(), session.get(),
                worked.get());
    }

    /** The agent's conversation on the request's issue, started if there is none. */
    private Talk open(RunRequest request, String readTo, String issueText) throws RunFailed {
        SessionStore.Session session = sessions.open(request.repoId(),
                ((Target.OnIssue) request.target()).issue().number(), request.starter().agentId());
        try {
            return new Talk(session, sessions.directory(session.id()), session.sessionId(), readTo, issueText);
        } catch (IOException e) {
            throw new RunFailed("Could not keep the agent's conversation: " + e.getMessage());
        }
    }

    /** What has been written since the agent last read the thread, leaving out what its own last run said. */
    private static List<IssueComment> news(List<IssueComment> comments, SessionStore.Session session) {
        String own = COMMENT_MARKER.formatted(session.lastRunId());
        return comments.stream()
                .filter(comment -> session.readTo() == null
                        || Instant.parse(comment.createdAt()).isAfter(Instant.parse(session.readTo())))
                .filter(comment -> !comment.body().contains(own))
                .toList();
    }

    private void write(long runId, String prompt) throws RunFailed {
        try {
            Files.writeString(Files.createDirectories(log.directory(runId).resolve("input")).resolve("prompt.md"), prompt);
        } catch (IOException e) {
            throw new RunFailed("Could not write the run's input: " + e.getMessage());
        }
    }

    /** One listener failing must not keep the others from hearing that the run ended. */
    private void tellListeners(Run run) {
        for (RunListener listener : listeners) {
            try {
                listener.finished(run);
            } catch (RuntimeException e) {
                LOG.error("{} failed after run {} ended", listener.getClass().getSimpleName(), run.id(), e);
            }
        }
    }

    private static String describe(RunRequest request) {
        String repo = request.repo().owner() + "/" + request.repo().name();
        return switch (request.target()) {
            case Target.OnIssue onIssue -> repo + "#" + onIssue.issue().number();
            case Target.OnBranch onBranch -> repo + "@" + onBranch.branch();
        };
    }

    /** The label that ties filed issues to the skill that raised them. */
    static String skillLabel(String skill) {
        String label = LABEL + ":" + skill;
        return label.length() > MAX_LABEL ? label.substring(0, MAX_LABEL) : label;
    }

    /** Everything up to the moment the container can start. */
    private Prepared prepare(long runId, RunRequest request)
            throws RunFailed, GitFailed, SandboxFailed, InterruptedException {
        Path directory = log.directory(runId);
        String boundary = RunPrompt.boundary();
        Checkout checkout;
        String prompt;
        String fresh;
        Talk talk = null;
        long latestComment = 0;
        switch (request.target()) {
            case Target.OnIssue onIssue -> {
                Issue issue = onIssue.issue();
                log.append(runId, "Reading the issue and its comments…");
                List<IssueComment> comments = answer(request.access().github().listComments(request.repo(), issue.number()),
                        "Could not read the issue's comments");
                GitHubRepo repo = answer(request.access().github().getRepo(request.repo()), "Could not read the repo");
                // One branch per issue, so each run builds on the last and the pull request follows along.
                checkout = checkOut(runId, request, repo.defaultBranch(), branchFor(issue.number()));
                fresh = RunPrompt.forIssue(request.skillName(), request.repo(), workspace(checkout),
                        request.starter().extraInstructions(), issue, comments, boundary);
                latestComment = comments.stream().filter(comment -> !comment.body().contains(COMMENT_MARKER_START))
                        .mapToLong(IssueComment::id).reduce(0, (earlier, later) -> later);
                prompt = fresh;
                if (request.starter().remembers()) {
                    String issueText = Integer.toHexString((issue.title() + "\n" + issue.body()).hashCode());
                    talk = open(request, comments.stream().map(IssueComment::createdAt).max(String::compareTo).orElse(null),
                            issueText);
                    if (talk.resume() != null) {
                        log.append(runId, "Continuing the conversation from run " + talk.session().lastRunId() + ".");
                        prompt = RunPrompt.continued(request.repo(), workspace(checkout),
                                issueText.equals(talk.session().issueText()) ? null : issue,
                                news(comments, talk.session()), boundary);
                    }
                }
            }
            case Target.OnBranch onBranch -> {
                List<FiledIssue> filed = answer(request.access().github().listFiled(request.repo(), skillLabel(request.skillName())),
                        "Could not read what this skill has raised before");
                checkout = checkOut(runId, request, onBranch.branch(),
                        "geschaeftsfuehrer/job-" + request.skillName() + "-run-" + runId);
                fresh = RunPrompt.forJob(request.skillName(), request.repo(), workspace(checkout),
                        request.starter().extraInstructions(), filed, boundary);
                prompt = fresh;
            }
        }
        AppEnvironment environment = environmentFor(runId, request, checkout);
        String aboutTheEnvironment = (environment.phone() ? RunPrompt.phone(System.getProperty("os.arch")) : "")
                + (environment.database() ? RunPrompt.database() : "");
        write(runId, prompt + aboutTheEnvironment);
        writeInput(runId, directory, checkout, request, environment);

        sandbox.ensureEngine(entry -> log.append(runId, entry));
        String image = sandbox.ensureImage(request.baseImage(), entry -> log.append(runId, entry));
        return new Prepared(checkout, image, fresh + aboutTheEnvironment, talk, latestComment, environment, null);
    }

    /**
     * The skill, a folder for issue drafts, the key to the run's phone when it has one, and its
     * database's project folder when it has one.
     */
    private void writeInput(long runId, Path directory, Checkout checkout, RunRequest request, AppEnvironment environment)
            throws RunFailed {
        try {
            SkillFile.write(directory.resolve("skills"), request.skillName(), request.skillDescription(),
                    request.skillInstructions());
            // The agent writes its issue drafts here as another user, so anyone may write.
            Files.createDirectories(directory.resolve("issues")).toFile().setWritable(true, false);
            if (environment.phone()) {
                AdbKey.write(directory.resolve("input"));
                // The agent saves its screenshots here as another user, so anyone may write.
                Files.createDirectories(directory.resolve("screenshots")).toFile().setWritable(true, false);
            }
            if (environment.database()) {
                stack.prepare(runId, directory, checkout.repo(), environment.supabaseConfig());
            }
        } catch (IOException e) {
            throw new RunFailed("Could not write the run's input: " + e.getMessage());
        }
    }

    /** Gives the run its network, and the phone and database it is to have. Answers the run as it then is. */
    private Prepared surround(long runId, Prepared prepared) throws SandboxFailed {
        sandbox.ensureNetwork(runId, entry -> log.append(runId, entry));
        if (prepared.environment().phone()) {
            sandbox.startPhone(runId, log.directory(runId).resolve("input").resolve(AdbKey.PUBLIC).toAbsolutePath(),
                    entry -> log.append(runId, entry));
        }
        Prepared surrounded = prepared.environment().database()
                ? prepared.with(stack.start(runId, stackProject(runId), entry -> log.append(runId, entry)))
                : prepared;
        around.put(runId, new Around(prepared.environment().phone(), prepared.environment().database()));
        log.append(runId, "Starting the agent in " + prepared.image() + "…");
        return surrounded;
    }

    /** What the run's own environment holds: what the repo calls for, if the run is to have it, and can. */
    private AppEnvironment environmentFor(long runId, RunRequest request, Checkout checkout) throws GitFailed {
        if (!request.starter().appEnvironment()) {
            return AppEnvironment.NONE;
        }
        AppEnvironment environment = AppEnvironment.of(checkout.repo(),
                git.fileOn(request.repo(), checkout.baseBranch(), SUPABASE_CONFIG).orElse(null));
        if (environment.phone() && !sandbox.canRunPhones()) {
            log.append(runId, "The repo has an Android app, but phones need Geschäftsführer's own Colima VM, so this run has none.");
            return environment.withoutPhone();
        }
        return environment;
    }

    private Path stackProject(long runId) {
        return log.directory(runId).resolve("supabase-project").toAbsolutePath();
    }

    /** Stops what the run started beside the agent, and removes its network. */
    private void tearDown(long runId) {
        around.remove(runId);
        if (Files.exists(stackProject(runId))) {
            stack.stop(stackProject(runId));
        }
        sandbox.removeNetwork(runId);
    }

    private Checkout checkOut(long runId, RunRequest request, String baseBranch, String branch) throws GitFailed {
        store.branch(runId, branch);
        Checkout checkout = git.checkOut(request.access().git(), request.repo(), baseBranch, branch,
                log.directory(runId));
        log.append(runId, checkout.continued()
                ? "Continuing on " + branch + "."
                : "Started " + branch + " from " + baseBranch + ".");
        return checkout;
    }

    private static Workspace workspace(Checkout checkout) {
        return new Workspace(checkout.branch(), checkout.baseBranch(), checkout.continued());
    }

    private Job job(long runId, RunRequest request, Prepared prepared, Talk talk) {
        Path directory = log.directory(runId);
        return new Job(runId, prepared.image(), prepared.checkout().repo(), directory.resolve("input"),
                directory.resolve("skills"), directory.resolve("issues"), request.model(),
                request.access().authorName(), request.access().authorEmail(),
                talk == null ? null : new DockerSandbox.Conversation(talk.directory(), talk.resume()),
                prepared.environment().phone(), prepared.database(),
                prepared.environment().phone() ? directory.resolve("screenshots") : null);
    }

    /**
     * Sends a successful run's work to GitHub: its commits as a pull request, its closing message
     * as a comment on the issue it ran on, and the issues it wants raised.
     */
    private void deliver(long runId, RunRequest request, Prepared prepared, String result)
            throws RunFailed, GitFailed {
        Checkout checkout = prepared.checkout();
        String marker = COMMENT_MARKER.formatted(runId);
        String pullRequest = pullRequest(runId, request, checkout, result);
        String comment = null;
        if (request.target() instanceof Target.OnIssue onIssue) {
            Closing closing = Closing.of(result);
            closing.reaction().ifPresent(reaction ->
                    react(runId, request, onIssue.issue().number(), prepared.latestComment(), reaction));
            String words = closing.comment().orElse("") + (pullRequest == null ? "" : "\n\nPull request: " + pullRequest)
                    + screenshots(runId, request);
            if (!words.isBlank()) {
                comment = answer(request.access().github().createComment(request.repo(), onIssue.issue().number(),
                                words.strip() + "\n\n" + continueLink(request.repoId(), onIssue.issue().number())
                                        + "\n\n" + marker), "Could not comment on the issue");
                log.append(runId, "Commented: " + comment);
            }
        }
        store.delivered(runId, comment, pullRequest);

        IssueDrafts drafts = IssueDrafts.read(log.directory(runId).resolve("issues"), maxIssues);
        drafts.notes().forEach(note -> log.append(runId, note));
        Optional<Board> board = drafts.drafts().isEmpty() ? Optional.empty() : boardOf(runId, request);
        for (IssueDrafts.Draft draft : drafts.drafts()) {
            Raised raised = answer(request.access().github().createIssue(request.repo(), new IssueDraft(draft.title(),
                            draft.body() + "\n\n" + marker, List.of(LABEL, skillLabel(request.skillName())))),
                    "Could not raise \"" + draft.title() + "\"");
            store.filed(runId, draft.title(), raised.url());
            log.append(runId, "Raised: " + raised.url());
            board.ifPresent(found -> log.append(runId, onBoard(request, found, raised)));
        }
    }

    /** The most screenshots one comment shows, and the largest one it takes. */
    private static final int MOST_SCREENSHOTS = 10;
    private static final long LARGEST_SCREENSHOT = 5L * 1024 * 1024;

    /**
     * The screenshots the agent saved, pushed to the repo's screenshot branch, as pictures for its
     * comment. Screenshots that cannot be pushed are said in the log and left out; the run still counts.
     */
    private String screenshots(long runId, RunRequest request) {
        List<Path> pictures = Screenshots.in(log.directory(runId).resolve("screenshots"), MOST_SCREENSHOTS, LARGEST_SCREENSHOT);
        if (pictures.isEmpty()) {
            return "";
        }
        try {
            List<String> paths = git.pushScreenshots(request.access().git(), request.repo(), runId, pictures,
                    request.access().authorName(), request.access().authorEmail());
            log.append(runId, "Pushed " + paths.size() + " screenshot(s) to " + GitWorkspace.SCREENSHOTS + ".");
            String web = environment.getProperty("geschaeftsfuehrer.github.web-url", "https://github.com")
                    + "/" + request.repo().owner() + "/" + request.repo().name() + "/blob/" + GitWorkspace.SCREENSHOTS + "/";
            StringBuilder shown = new StringBuilder("\n\n");
            paths.forEach(path -> shown.append("![").append(path.substring(path.indexOf('/') + 1)).append("](")
                    .append(web).append(path).append("?raw=true)\n"));
            return shown.toString();
        } catch (GitFailed e) {
            log.append(runId, "The screenshots could not be pushed, so the comment goes without them. " + e.getMessage());
            return "";
        }
    }

    /** The branch the agents' work on an issue is on. */
    public static String branchFor(int issue) {
        return "geschaeftsfuehrer/issue-" + issue;
    }

    /**
     * A link under what the agent says, to pick the issue up by hand: it leads to this app on the
     * person's own machine, which opens Claude there. GitHub shows only http links, so it cannot
     * open Claude itself. The port is read when needed: it is only known once the app is up.
     */
    private String continueLink(long repoId, int issue) {
        return "<sub>[Continue locally](http://127.0.0.1:%s/continue/%d/%d)</sub>"
                .formatted(environment.getProperty("local.server.port"), repoId, issue);
    }

    /** The project's board as it is now, to put raised issues on. Empty when there is none or it cannot be read. */
    private Optional<Board> boardOf(long runId, RunRequest request) {
        if (request.access().board() == null) {
            return Optional.empty();
        }
        if (request.access().github().board(request.access().board()) instanceof GitHubResult.Ok<Board> read) {
            return Optional.of(read.value());
        }
        log.append(runId, "The board could not be read, so what is raised is not put on it.");
        return Optional.empty();
    }

    /**
     * Puts a raised issue on the board, in its first column, where new work waits. An issue that
     * exists but is not on the board is easy to miss, and still better than no issue: failing
     * here is said in the log and is not the run's failure. Answers what to say.
     */
    private static String onBoard(RunRequest request, Board board, Raised raised) {
        GitHubClient github = request.access().github();
        if (raised.nodeId() == null || board.columns().isEmpty()) {
            return "Could not put it on the board.";
        }
        if (!(github.addToBoard(request.access().board(), board, raised.nodeId()) instanceof GitHubResult.Ok<String> card)) {
            return "Could not put it on the board. That needs Projects: Read and write under Organization permissions.";
        }
        Board.Column first = board.columns().get(0);
        return github.moveItem(request.access().board(), board, card.value(), first) instanceof GitHubResult.Ok<String>
                ? "On the board, in " + first.name() + "."
                : "On the board, but it could not be placed in " + first.name() + ".";
    }

    /** Puts the agent's reaction on the comment it answers, or on the issue when there is none. It is a courtesy: failing is not the run's failure. */
    private void react(long runId, RunRequest request, int issue, long latestComment, String reaction) {
        GitHubResult<Long> reacted = latestComment == 0
                ? request.access().github().reactToIssue(request.repo(), issue, reaction)
                : request.access().github().reactToComment(request.repo(), latestComment, reaction);
        log.append(runId, switch (reacted) {
            case GitHubResult.Ok<Long> ok -> "Reacted with " + reaction + " to the "
                    + (latestComment == 0 ? "issue." : "latest comment.");
            case GitHubResult.Failed<Long> failed -> "Could not react with " + reaction + ". " + failed.failure().message();
        });
    }

    /** Pushes this run's commits, if any, and answers the pull request they are in. */
    private String pullRequest(long runId, RunRequest request, Checkout checkout, String result)
            throws RunFailed, GitFailed {
        int commits = git.collect(checkout);
        if (commits == 0) {
            return null;
        }
        log.append(runId, "Pushing " + commits + " commit(s) on " + checkout.branch() + "…");
        git.push(request.access().git(), request.repo(), checkout);
        String pushed = "Pushed " + checkout.branch() + " but could not ";
        Optional<String> open = checkout.continued()
                ? answer(request.access().github().findOpenPullRequest(request.repo(), checkout.branch()), pushed + "look for its pull request")
                : Optional.empty();
        if (open.isPresent()) {
            log.append(runId, "Updated " + open.get());
            return open.get();
        }
        PullRequestDraft draft = switch (request.target()) {
            case Target.OnIssue onIssue -> new PullRequestDraft(onIssue.issue().title(), checkout.branch(),
                    checkout.baseBranch(), result + "\n\nRefs #" + onIssue.issue().number());
            case Target.OnBranch onBranch -> new PullRequestDraft(request.skillName() + ": changes from run " + runId,
                    checkout.branch(), checkout.baseBranch(), result);
        };
        String opened = answer(request.access().github().createPullRequest(request.repo(), draft), pushed + "open the pull request");
        log.append(runId, "Opened " + opened);
        return opened;
    }

    private static <T> T answer(GitHubResult<T> result, String whatFailed) throws RunFailed {
        return switch (result) {
            case GitHubResult.Ok<T> ok -> ok.value();
            case GitHubResult.Failed<T> failed -> throw new RunFailed(whatFailed + ". " + failed.failure().message());
        };
    }
}
