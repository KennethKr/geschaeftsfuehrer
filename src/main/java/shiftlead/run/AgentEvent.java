package shiftlead.run;

import java.util.List;
import java.util.Optional;

/** One line of the agent's event stream: what to show in the log, and the outcome if this line carries it. */
public record AgentEvent(List<String> lines, Optional<Outcome> outcome) {

    static final AgentEvent NOTHING = new AgentEvent(List.of(), Optional.empty());

    /** How the agent's turn ended, and its closing message. */
    public record Outcome(boolean ok, String text) {}
}
