package geschaeftsfuehrer.agent;

import java.time.Clock;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunListener;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.run.RunStatus;

/**
 * Hands an issue on when an agent's run is done. The agent only reports its conclusion, as the
 * "Status:" line its message starts with; where that leads is a rule a person wrote on the agent.
 * Agents passing an issue between them for too long are stopped, and the issue waits for a person.
 */
@Component
public class AgentMoves implements RunListener {

    private static final Logger LOG = LoggerFactory.getLogger(AgentMoves.class);
    private static final Pattern STATUS = Pattern.compile("(?i)\\s*status:\\s*(.+)");

    private final AgentStore agents;
    private final ProjectStore projects;
    private final BoardStore board;
    private final GitHubIdentity identity;
    private final Clock clock;
    private final int maxHops;

    AgentMoves(AgentStore agents, ProjectStore projects, BoardStore board, GitHubIdentity identity, Clock clock,
            @Value("${geschaeftsfuehrer.agents.max-hops}") int maxHops) {
        this.agents = agents;
        this.projects = projects;
        this.board = board;
        this.identity = identity;
        this.clock = clock;
        this.maxHops = maxHops;
    }

    /** What the run concluded: the first line of its message, if that is a status line. */
    public static Optional<String> status(String result) {
        if (result == null) {
            return Optional.empty();
        }
        Matcher line = STATUS.matcher(result.lines().findFirst().orElse(""));
        return line.matches() ? Optional.of(line.group(1).strip().toLowerCase()) : Optional.empty();
    }

    @Override
    public void finished(Run run) {
        if (run.status() != RunStatus.SUCCEEDED || run.agentId() == null || run.job()) {
            return;
        }
        Optional<Agent> agent = agents.agent(run.agentId());
        Optional<String> column = agent.flatMap(mover -> status(run.result())
                .map(status -> board.rules(mover.id()).get(status)));
        Optional<BoardStore.Item> item = board.item(run.projectId(), run.repoId(), run.issueNumber());
        if (column.isEmpty() || item.isEmpty() || column.get().equals(item.get().column())) {
            return; // no rule for this conclusion, not on the board, or already there
        }
        try {
            move(run, agent.get(), item.get(), column.get());
        } catch (RuntimeException e) {
            LOG.error("Moving {} after run {} failed unexpectedly", run.target(), run.id(), e);
        }
    }

    /**
     * The agent starts on an issue: if it has a column to work in, the issue goes there. This is
     * not a hand-over, so it counts for nothing and says nothing on the issue; the trail has it.
     */
    public void takeUp(Agent agent, Run run) {
        if (agent.workingColumn() == null || run.job()) {
            return;
        }
        Optional<BoardStore.Item> item = board.item(run.projectId(), run.repoId(), run.issueNumber());
        if (item.isEmpty() || agent.workingColumn().equals(item.get().column())) {
            return; // not on the board, or already where it is worked on
        }
        Optional<Long> event = board.record(run.projectId(), run.repoId(), run.issueNumber(), BoardWatcher.MOVED,
                "start-" + run.id(), agent.name() + " takes it to " + agent.workingColumn(),
                clock.instant().toString(), "");
        if (event.isEmpty()) {
            return; // this run has taken it up already
        }
        Optional<String> problem = moveOnGitHub(run, item.get(), agent.workingColumn());
        if (problem.isEmpty()) {
            board.remember(run.projectId(), new BoardStore.Item(item.get().itemId(), item.get().repoId(),
                    item.get().issueNumber(), agent.workingColumn()));
        }
        board.outcome(event.get(), problem.map(why -> "Not moved: " + why).orElse("Moved."));
    }

    private void move(Run run, Agent agent, BoardStore.Item item, String column) {
        String marker = "\n\n" + RunService.COMMENT_MARKER.formatted(run.id());
        String now = clock.instant().toString();
        long event = board.record(run.projectId(), run.repoId(), run.issueNumber(), BoardWatcher.MOVED,
                "run-" + run.id(), agent.name() + " moves it to " + column, now, "").orElseThrow();
        if (board.hops(run.repoId(), run.issueNumber()) >= maxHops) {
            board.outcome(event, "Not moved: agents have passed this issue between them " + maxHops
                    + " times. It waits for a person.");
            comment(run, "Geschäftsführer's agents have passed this issue between them " + maxHops + " times without"
                    + " settling it, so it stays in **" + item.column() + "** until a person comments or moves it."
                    + marker);
            return;
        }
        Optional<String> problem = moveOnGitHub(run, item, column);
        if (problem.isPresent()) {
            board.outcome(event, "Not moved: " + problem.get());
            return;
        }
        board.remember(run.projectId(), new BoardStore.Item(item.itemId(), item.repoId(), item.issueNumber(), column));
        board.hopped(run.repoId(), run.issueNumber());
        comment(run, "Moved to **" + column + "**." + marker);
        agents.onColumn(run.projectId(), column).ifPresentOrElse(
                next -> board.wakeNow(event, next, run.repoId(), run.issueNumber(), clock.instant()),
                () -> board.outcome(event, "Moved. No agent works on " + column + "."));
    }

    /** Empty when the card was moved; otherwise why it was not. */
    private Optional<String> moveOnGitHub(Run run, BoardStore.Item item, String column) {
        Optional<Project> project = projects.project(run.projectId());
        Optional<BoardRef> ref = project.map(Project::boardUrl).flatMap(BoardRef::parse);
        if (ref.isEmpty()) {
            return Optional.of("the project has no board.");
        }
        GitHubClient github = identity.clientFor(project.get());
        if (!(github.board(ref.get()) instanceof GitHubResult.Ok<Board> read)) {
            return Optional.of("the board could not be read.");
        }
        Optional<Board.Column> target = read.value().column(column);
        if (target.isEmpty()) {
            return Optional.of("the board has no column called " + column + ".");
        }
        return switch (github.moveItem(ref.get(), read.value(), item.itemId(), target.get())) {
            case GitHubResult.Ok<String> moved -> Optional.empty();
            case GitHubResult.Failed<String> failed -> Optional.of(failed.failure().message()
                    + " To move cards the token needs Projects: Read and write under Organization permissions.");
        };
    }

    private void comment(Run run, String text) {
        projects.project(run.projectId()).ifPresent(project -> projects.repo(run.repoId()).ifPresent(repo ->
                identity.clientFor(project).createComment(repo.ref(), run.issueNumber(), text)));
    }
}
