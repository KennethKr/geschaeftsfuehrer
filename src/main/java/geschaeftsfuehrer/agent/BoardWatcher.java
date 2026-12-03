package geschaeftsfuehrer.agent;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.IssueComment;
import geschaeftsfuehrer.github.model.RepoComment;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.project.RunTargets;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunLimits;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.run.RunStore;

/**
 * Watches boards for the agents that work on their columns. GitHub does not say when a board
 * changes, so each look compares the board with the last snapshot. An issue entering a column,
 * or a person who can push commenting on one that is there, wakes the column's agent.
 * The agent starts once the issue has been quiet for a while, so several things in a row
 * become one run. Everything noticed is recorded, with what was done about it.
 */
@Component
public class BoardWatcher {

    private static final Logger LOG = LoggerFactory.getLogger(BoardWatcher.class);

    static final String ENTERED = "entered";
    static final String COMMENTED = "commented";
    static final String MOVED = "moved";
    public static final String ALL = "all";
    /** The reaction a comment gets when it has woken an agent. */
    static final String NOTICED = "eyes";

    private final BoardStore board;
    private final AgentStore agents;
    private final ProjectStore projects;
    private final RunStore runs;
    private final AgentStarter starter;
    private final GitHubIdentity identity;
    private final RunLimits limits;
    private final Duration quiet;
    private final Duration maxAge;

    /** Why a project's board could not be read on the last look, by project. */
    private final Map<Long, String> problems = new ConcurrentHashMap<>();

    BoardWatcher(BoardStore board, AgentStore agents, ProjectStore projects, RunStore runs, AgentStarter starter,
            GitHubIdentity identity, RunLimits limits,
            @Value("${geschaeftsfuehrer.agents.quiet}") Duration quiet,
            @Value("${geschaeftsfuehrer.agents.max-age}") Duration maxAge) {
        this.board = board;
        this.agents = agents;
        this.projects = projects;
        this.runs = runs;
        this.starter = starter;
        this.identity = identity;
        this.limits = limits;
        this.quiet = quiet;
        this.maxAge = maxAge;
    }

    /** Looks at every watched board and its repos' comments, then starts the agents whose wait is over. */
    public void look(Instant now) {
        List<Project> watched = board.watched();
        // A project that is no longer watched has no problem worth reporting.
        problems.keySet().retainAll(watched.stream().map(Project::id).toList());
        read(watched, now);
    }

    /** Between the full looks: only the boards an eager agent works on, so a person talking with one is not kept waiting. */
    void glance(Instant now) {
        read(board.watchedClosely(), now);
    }

    private void read(List<Project> watched, Instant now) {
        for (Project project : watched) {
            Optional<BoardRef> ref = BoardRef.parse(project.boardUrl());
            if (ref.isPresent()) {
                switch (identity.clientFor(project).board(ref.get())) {
                    case GitHubResult.Ok<Board> read -> {
                        problems.remove(project.id());
                        compare(project, read.value(), now);
                    }
                    case GitHubResult.Failed<Board> failed ->
                            problems.put(project.id(), "Could not read the board. " + failed.failure().message());
                }
            }
        }
        startDue(now);
    }

    /** Why the project's board could not be read on the last look, if it could not. */
    public Optional<String> problem(long projectId) {
        return Optional.ofNullable(problems.get(projectId));
    }

    private void compare(Project project, Board now, Instant time) {
        Map<String, Repo> repos = projects.reposOf(project.id()).stream()
                .collect(Collectors.toMap(repo -> repo.fullName().toLowerCase(), repo -> repo));
        boolean firstLook = !board.seen(project.id());
        Map<String, BoardStore.Item> before = board.snapshot(project.id());
        Set<String> present = new HashSet<>();
        for (Board.Item item : now.items()) {
            Repo repo = repos.get((item.repo().owner() + "/" + item.repo().name()).toLowerCase());
            if (repo == null) {
                continue; // an issue from a repo this project does not have
            }
            present.add(item.id());
            BoardStore.Item was = before.get(item.id());
            board.remember(project.id(), new BoardStore.Item(item.id(), repo.id(), item.issueNumber(), item.column()));
            boolean moved = item.column() != null && (was == null || !item.column().equals(was.column()));
            // The first look only takes note: what is already on the board is not news.
            if (moved && !firstLook) {
                entered(project, repo, item, time);
            }
        }
        board.forgetAllBut(project.id(), present);
        board.markSeen(project.id(), time);
        repos.values().forEach(repo -> comments(project, repo, time));
    }

    /** A person moved an issue into a column. */
    private void entered(Project project, Repo repo, Board.Item item, Instant now) {
        board.touchedByAPerson(repo.id(), item.issueNumber());
        agents.onColumn(project.id(), item.column()).ifPresent(agent ->
                board.record(project.id(), repo.id(), item.issueNumber(), ENTERED,
                                item.id() + "|" + item.column() + "|" + item.since(), "Moved to " + item.column(),
                                item.since(), "")
                        .ifPresent(event -> wakeIfDue(event, agent, repo, item.issueNumber(), item.since(), now)));
    }

    private void comments(Project project, Repo repo, Instant now) {
        Optional<String> since = board.commentsSeenTo(repo.id());
        if (since.isEmpty()) {
            board.commentsSeenTo(repo.id(), now.toString()); // comments before the first look are not news
            return;
        }
        if (!(identity.clientFor(project).commentsSince(repo.ref(), since.get())
                instanceof GitHubResult.Ok<List<RepoComment>> read)) {
            return; // the next look asks again from the same point
        }
        for (RepoComment comment : read.value()) {
            board.item(project.id(), repo.id(), comment.issueNumber())
                    .filter(item -> item.column() != null)
                    .flatMap(item -> agents.onColumn(project.id(), item.column()))
                    .ifPresent(agent -> commented(project, repo, agent, comment, now));
            board.commentsSeenTo(repo.id(), comment.createdAt());
        }
    }

    private void commented(Project project, Repo repo, Agent agent, RepoComment comment, Instant now) {
        Optional<Long> event = board.record(project.id(), repo.id(), comment.issueNumber(), COMMENTED,
                Long.toString(comment.id()), "Comment by " + comment.author(), comment.createdAt(), "");
        if (event.isEmpty()) {
            return;
        }
        // Geschäftsführer's own: by its marker when it comments as the person, by its account when it is an app.
        if (comment.body().contains(RunService.COMMENT_MARKER_START) || identity.bots().contains(comment.author())) {
            board.outcome(event.get(), "Ignored: Geschäftsführer's own comment.");
        } else if (!IssueComment.trusted(comment.authorAssociation())) {
            board.outcome(event.get(), "Ignored: " + comment.author() + " cannot push to the repo.");
        } else {
            board.touchedByAPerson(repo.id(), comment.issueNumber());
            if (wakeIfDue(event.get(), agent, repo, comment.issueNumber(), comment.createdAt(), now)) {
                // So its author can see on GitHub that an answer is on its way. Nothing depends on it.
                identity.clientFor(project).reactToComment(repo.ref(), comment.id(), NOTICED);
            }
        }
    }

    /** Wakes the agent for something a person did, and answers whether it did: not when it is too old or from before the agent was watching. */
    private boolean wakeIfDue(long event, Agent agent, Repo repo, int issueNumber, String happenedAt, Instant now) {
        Instant happened = Instant.parse(happenedAt);
        if (happened.isBefore(now.minus(maxAge))) {
            board.outcome(event, "Too old to act on.");
            return false;
        } else if (happened.isBefore(Instant.parse(agent.lastDueAt()))) {
            board.outcome(event, "Ignored: happened before " + agent.name() + " started watching.");
            return false;
        } else if (agent.eager()) {
            board.wakeNow(event, agent, repo.id(), issueNumber, now);
        } else {
            board.wake(repo.id(), issueNumber, agent.id(), event, now.plus(quiet));
            board.outcome(event, "Waiting for a quiet moment, then " + agent.name() + " starts.");
        }
        return true;
    }

    /** Starts the agents whose wait is over, as far as there is room. */
    public void startDue(Instant now) {
        for (BoardStore.Wake wake : board.wakes()) {
            if (Instant.parse(wake.notBefore()).isAfter(now)) {
                continue;
            }
            Optional<Agent> agent = agents.agent(wake.agentId()).filter(Agent::enabled);
            boolean stillThere = agent.isPresent() && board.item(agent.get().projectId(), wake.repoId(),
                    wake.issueNumber()).filter(item -> agent.get().boardColumn().equals(item.column())).isPresent();
            if (!stillThere) {
                board.asleep(wake.repoId(), wake.issueNumber());
                board.outcome(wake.eventId(), agent.isEmpty()
                        ? "Nothing started: the agent is switched off."
                        : "Nothing started: the issue left the column.");
            } else if (runs.activeOn(wake.repoId(), wake.issueNumber())) {
                board.outcome(wake.eventId(), agent.get().name() + " starts again when its current run ends.");
            } else if (room(agent.get()) != RunLimits.Room.FREE) {
                board.outcome(wake.eventId(), agent.get().name() + " is waiting for a free slot"
                        + (room(agent.get()) == RunLimits.Room.PROJECT_BUSY ? " in this project." : "."));
            } else {
                start(wake, agent.get());
            }
        }
    }

    private RunLimits.Room room(Agent agent) {
        return limits.roomIn(agent.projectId());
    }

    private void start(BoardStore.Wake wake, Agent agent) {
        board.asleep(wake.repoId(), wake.issueNumber());
        try {
            Run run = starter.startOnIssue(agent, wake.repo() + "#" + wake.issueNumber(), "board");
            board.outcome(wake.eventId(), agent.name() + " started run " + run.id() + ".");
        } catch (RunTargets.Rejected rejected) {
            LOG.warn("Agent {} could not start on {}#{}: {}", agent.name(), wake.repo(), wake.issueNumber(),
                    rejected.getMessage());
            agents.failed(agent.id(), rejected.getMessage());
            board.outcome(wake.eventId(), agent.name() + " could not start: " + rejected.getMessage());
        }
    }
}
