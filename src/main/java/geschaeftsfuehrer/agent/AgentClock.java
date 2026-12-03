package geschaeftsfuehrer.agent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import geschaeftsfuehrer.project.RunTargets;
import geschaeftsfuehrer.run.RunLimits;
import geschaeftsfuehrer.run.RunStore;
import geschaeftsfuehrer.run.SessionStore;

/**
 * Once a minute, looks at the boards for the agents that work on columns, and starts scheduled
 * agents when their time comes. Runs share one Claude usage window, so only
 * a few go at once and the rest wait their turn. A moment that passed while Geschäftsführer was not
 * running is made up for once, if it is recent enough.
 */
@Component
public class AgentClock {

    private static final Logger LOG = LoggerFactory.getLogger(AgentClock.class);

    private final AgentStore agents;
    private final RunStore runs;
    private final AgentStarter starter;
    private final BoardWatcher watcher;
    private final SessionStore sessions;
    private final Clock clock;
    private final RunLimits limits;
    private final Duration catchUp;
    private final Instant readyAt;
    private final boolean ticking;

    /** Agents that are due and waiting for a free slot, first come first served. */
    private final Set<Long> waiting = new LinkedHashSet<>();

    public AgentClock(AgentStore agents, RunStore runs, AgentStarter starter, BoardWatcher watcher,
            SessionStore sessions, Clock clock,
            RunLimits limits,
            @Value("${geschaeftsfuehrer.agents.catch-up}") Duration catchUp,
            @Value("${geschaeftsfuehrer.agents.startup-delay}") Duration startupDelay,
            @Value("${geschaeftsfuehrer.agents.clock}") boolean ticking) {
        this.agents = agents;
        this.runs = runs;
        this.starter = starter;
        this.watcher = watcher;
        this.sessions = sessions;
        this.clock = clock;
        this.limits = limits;
        this.catchUp = catchUp;
        this.readyAt = clock.instant().plus(startupDelay);
        this.ticking = ticking;
    }

    /** Once a minute. Holds off just after start-up, so opening the app does not set containers going at once. */
    @Scheduled(fixedDelayString = "PT1M")
    public void everyMinute() {
        if (ticking && !clock.instant().isBefore(readyAt)) {
            tick(ZonedDateTime.now(clock));
        }
    }

    /** Every few seconds, for the boards an eager agent works on. */
    @Scheduled(fixedDelayString = "${geschaeftsfuehrer.agents.glance-every}")
    void everyFewSeconds() {
        if (ticking && !clock.instant().isBefore(readyAt)) {
            glance(clock.instant());
        }
    }

    public synchronized void glance(Instant now) {
        watcher.glance(now);
    }

    /** Lines up every agent whose time has come by {@code now}, then starts as many as there is room for. */
    public synchronized void tick(ZonedDateTime now) {
        watcher.look(now.toInstant());
        sessions.sweep(now.toInstant());
        for (Agent agent : agents.scheduled()) {
            due(agent, now).ifPresent(moment -> {
                agents.dealtWith(agent.id(), moment.toInstant());
                // An agent still busy with its last run skips this turn rather than piling up behind itself.
                if (!runs.runningFor(agent.id())) {
                    waiting.add(agent.id());
                }
            });
        }
        startWaiting();
    }

    public synchronized boolean isWaiting(long agentId) {
        return waiting.contains(agentId);
    }

    /** The latest moment the agent's schedule came round that has not been dealt with and is not too old. */
    private Optional<ZonedDateTime> due(Agent agent, ZonedDateTime now) {
        Optional<CronExpression> cron = AgentSchedule.parse(agent.cron());
        if (cron.isEmpty()) {
            return Optional.empty();
        }
        ZonedDateTime dealtWith = Instant.parse(agent.lastDueAt()).atZone(now.getZone());
        ZonedDateTime oldest = now.minus(catchUp);
        return AgentSchedule.latestDue(cron.get(), dealtWith.isBefore(oldest) ? oldest : dealtWith, now);
    }

    private void startWaiting() {
        Iterator<Long> next = waiting.iterator();
        while (next.hasNext()) {
            Optional<Agent> agent = agents.agent(next.next()).filter(Agent::enabled);
            RunLimits.Room room = agent.map(due -> limits.roomIn(due.projectId())).orElse(RunLimits.Room.FREE);
            if (room == RunLimits.Room.ALL_BUSY) {
                return;
            }
            // An agent whose own project is full keeps its place in line; those behind it may still start.
            if (room == RunLimits.Room.FREE) {
                next.remove();
                agent.ifPresent(this::start);
            }
        }
    }

    private void start(Agent agent) {
        try {
            starter.startJob(agent, "schedule");
        } catch (RunTargets.Rejected rejected) {
            LOG.warn("Agent {} could not start: {}", agent.name(), rejected.getMessage());
            agents.failed(agent.id(), rejected.getMessage());
        }
    }
}
