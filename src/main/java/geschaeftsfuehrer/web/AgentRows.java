package geschaeftsfuehrer.web;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import geschaeftsfuehrer.agent.Agent;
import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.agent.AgentSchedule;
import geschaeftsfuehrer.agent.AgentStore;
import geschaeftsfuehrer.agent.BoardStore;
import geschaeftsfuehrer.agent.BoardWatcher;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunStore;

/** The agents of a project as rows to show: each with when it works and what it is doing right now. */
@Component
public class AgentRows {

    /**
     * @param state    one word for a badge: running, waiting, watching, scheduled, or off
     * @param rules    for a column agent, where it moves an issue on, as a sentence; empty when it has no rules
     * @param inColumn how many issues sit in the agent's column; 0 for a scheduled agent
     * @param conversations how many issues it remembers a conversation on
     */
    record Row(Agent agent, String when, String rules, String state, String doing, Run last, int inColumn,
            int conversations) {}

    private final AgentStore agents;
    private final RunStore runs;
    private final BoardStore board;
    private final geschaeftsfuehrer.run.SessionStore sessions;
    private final BoardWatcher watcher;
    private final AgentClock agentClock;
    private final Clock clock;

    AgentRows(AgentStore agents, RunStore runs, BoardStore board, geschaeftsfuehrer.run.SessionStore sessions,
            BoardWatcher watcher, AgentClock agentClock, Clock clock) {
        this.agents = agents;
        this.runs = runs;
        this.board = board;
        this.sessions = sessions;
        this.watcher = watcher;
        this.agentClock = agentClock;
        this.clock = clock;
    }

    List<Row> of(long projectId) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return agents.agentsOf(projectId).stream().map(agent -> row(agent, now)).toList();
    }

    private Row row(Agent agent, ZonedDateTime now) {
        String when = agent.scheduled()
                ? agent.cron() + " on " + agent.repo() + (agent.branch() == null ? "" : "@" + agent.branch())
                : "issues in \"" + agent.boardColumn() + "\""
                        + (agent.workingColumn() == null ? "" : ", working in \"" + agent.workingColumn() + "\"")
                        + (agent.eager() ? ", without waiting" : "")
                        + (agent.remembers() ? ", remembering" : "");
        String rules = agent.scheduled() ? "" : board.rules(agent.id()).entrySet().stream()
                .map(rule -> rule.getKey() + " → " + rule.getValue()).collect(Collectors.joining(", "));
        String[] state = state(agent, now);
        return new Row(agent, when, rules, state[0], state[1], runs.lastOf(agent.id()).orElse(null),
                agent.scheduled() ? 0 : board.itemsIn(agent.projectId(), agent.boardColumn()).size(),
                sessions.countOf(agent.id()));
    }

    /** The agent's state as a word for its badge, and what it is doing in a few more. */
    private String[] state(Agent agent, ZonedDateTime now) {
        if (!agent.enabled()) {
            return new String[] {"off", "Switched off."};
        }
        if (runs.runningFor(agent.id())) {
            return new String[] {"running", "Running now."};
        }
        if (agentClock.isWaiting(agent.id())) {
            return new String[] {"waiting", "Waiting for a free slot."};
        }
        if (agent.scheduled()) {
            return new String[] {"scheduled", AgentSchedule.parse(agent.cron())
                    .flatMap(cron -> AgentSchedule.next(cron, now, 1).stream().findFirst())
                    .map(moment -> "Next: " + AgentSchedule.inWords(moment))
                    .orElse("Never comes round.")};
        }
        String waitingOn = board.wakes().stream().filter(wake -> wake.agentId() == agent.id())
                .map(wake -> "#" + wake.issueNumber()).collect(Collectors.joining(", "));
        if (!waitingOn.isEmpty()) {
            return new String[] {"waiting", "About to run on " + waitingOn + "."};
        }
        return watcher.problem(agent.projectId())
                .map(problem -> new String[] {"off", problem})
                .orElse(new String[] {"watching", "Watching the board."});
    }

    /** The badge's style for each state. */
    static final Map<String, String> BADGE = Map.of("running", "live", "waiting", "wait", "watching", "ok",
            "scheduled", "ok", "off", "off");
}
