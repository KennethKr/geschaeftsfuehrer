package geschaeftsfuehrer.run;

import java.util.List;
import java.util.Optional;

/** One line of the agent's event stream: what to show in the log, and the outcome if this line carries it. */
public record AgentEvent(List<String> lines, Optional<Outcome> outcome, Optional<String> session, boolean worked) {

    static final AgentEvent NOTHING = new AgentEvent(List.of(), Optional.empty());

    /**
     * @param session the CLI's name for the session, on the line that says it
     * @param worked  whether this line shows the agent doing something, and not only starting or ending
     */
    public AgentEvent {
    }

    AgentEvent(List<String> lines, Optional<Outcome> outcome) {
        this(lines, outcome, Optional.empty(), false);
    }

    /** How the agent's turn ended, and its closing message. */
    public record Outcome(boolean ok, String text) {}
}
