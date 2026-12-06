package geschaeftsfuehrer.agent;

import org.springframework.stereotype.Component;

import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunListener;

/**
 * Keeps count of how an agent's runs end. Failing or timing out counts against it; a success
 * wipes the slate. Being stopped by hand or cut off by a restart says nothing about the agent.
 */
@Component
public class AgentOutcomes implements RunListener {

    private final AgentStore agents;

    AgentOutcomes(AgentStore agents) {
        this.agents = agents;
    }

    @Override
    public void finished(Run run) {
        if (run.agentId() == null) {
            return;
        }
        switch (run.status()) {
            case SUCCEEDED -> agents.succeeded(run.agentId());
            case FAILED, TIMED_OUT -> {
                if (!run.environmentFailed()) {
                    agents.failed(run.agentId(), run.detail());
                }
            }
            default -> { }
        }
    }
}
