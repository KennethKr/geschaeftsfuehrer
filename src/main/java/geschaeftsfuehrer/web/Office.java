package geschaeftsfuehrer.web;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.stereotype.Component;

import geschaeftsfuehrer.agent.Agent;
import geschaeftsfuehrer.agent.BoardStore;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.run.RunLimits;
import geschaeftsfuehrer.run.RunLog;

/**
 * A project drawn as an office: every agent is a figure in the room its state puts it in.
 * Asleep in the bedroom when it is switched off or not due yet, at the board when it watches
 * its column, having a coffee when it has been woken but has not started, at a desk when it
 * works, and in the sick bay when it needs a person. The page only draws what this says.
 */
@Component
public class Office {

    static final String BEDROOM = "bedroom";
    static final String BOARD = "board";
    static final String COFFEE = "coffee";
    static final String DESKS = "desks";
    static final String SICK_BAY = "sickbay";

    /** How long after an agent moved an issue on it is still shown carrying it over. */
    private static final Duration HAND_OVER_SHOWN = Duration.ofSeconds(60);
    private static final int MAX_BUBBLE = 90;

    /**
     * One agent, as the page draws it.
     *
     * @param column the board column it works on, or null for a scheduled agent
     * @param note   what it is doing, in a few words
     * @param runId  the run it is working on, when it is at a desk
     * @param bubble the latest line of that run's log
     * @param url    where a click on the figure leads: its run when it works, otherwise the agent
     * @param phone    whether its run has a phone of its own
     * @param database whether its run has a database of its own
     */
    public record Figure(long agentId, String name, String room, String column, String note, Long runId,
            Integer issue, String bubble, String url, boolean phone, boolean database) {}

    /**
     * @param desks how many runs may go at once in this project: the office has that many desks
     */
    public record Scene(int desks, List<Figure> figures, List<BoardStore.HandOver> handOvers) {}

    /** One project as a floor of the building on the dashboard. */
    public record Floor(long projectId, String project, String url, int desks, List<Figure> figures) {}

    private final AgentRows rows;
    private final BoardStore board;
    private final ProjectStore projects;
    private final RunLog log;
    private final Clock clock;
    private final RunLimits limits;
    private final RunService runs;

    Office(AgentRows rows, BoardStore board, ProjectStore projects, RunLog log, Clock clock,
            RunLimits limits, RunService runs) {
        this.runs = runs;
        this.rows = rows;
        this.board = board;
        this.projects = projects;
        this.log = log;
        this.clock = clock;
        this.limits = limits;
    }

    public Scene of(long projectId) {
        String since = clock.instant().minus(HAND_OVER_SHOWN).truncatedTo(ChronoUnit.SECONDS).toString();
        return new Scene(limits.desksIn(projectId), figures(projectId), board.handOvers(projectId, since));
    }

    /** Every project that has an agent, as a floor. */
    public List<Floor> floors() {
        return projects.projects().stream()
                .map(project -> floor(project, figures(project.id())))
                .filter(floor -> !floor.figures().isEmpty())
                .toList();
    }

    private Floor floor(Project project, List<Figure> figures) {
        return new Floor(project.id(), project.name(), "/projects/" + project.id() + "/office", limits.desksIn(project.id()),
                figures);
    }

    private List<Figure> figures(long projectId) {
        return rows.of(projectId).stream().map(this::figure).toList();
    }

    private Figure figure(AgentRows.Row row) {
        Agent agent = row.agent();
        String room = room(row);
        if (room.equals(DESKS) && row.last() != null && row.last().running()) {
            Run run = row.last();
            RunService.Around around = runs.around(run.id());
            return new Figure(agent.id(), agent.name(), room, agent.boardColumn(), row.doing(), run.id(),
                    run.issueNumber(), latestLine(run.id()), "/runs/" + run.id(), around.phone(), around.database());
        }
        String note = room.equals(SICK_BAY) && agent.disabledReason() != null ? agent.disabledReason() : row.doing();
        return new Figure(agent.id(), agent.name(), room, agent.boardColumn(), note, null, null, null,
                "/agents/" + agent.id(), false, false);
    }

    private static String room(AgentRows.Row row) {
        return switch (row.state()) {
            case "running" -> DESKS;
            case "waiting" -> COFFEE;
            case "scheduled" -> BEDROOM;
            case "watching" -> BOARD;
            // "off": asleep when a person switched it off; otherwise something is wrong and it needs one.
            default -> !row.agent().enabled() && row.agent().disabledReason() == null ? BEDROOM : SICK_BAY;
        };
    }

    /** The last thing the run's log says, cut to fit a speech bubble. */
    private String latestLine(long runId) {
        String line = log.read(runId).lines().filter(text -> !text.isBlank())
                .reduce((earlier, later) -> later).orElse("").strip();
        return line.length() > MAX_BUBBLE ? line.substring(0, MAX_BUBBLE) + "…" : line;
    }
}
