package geschaeftsfuehrer.web;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import geschaeftsfuehrer.agent.Agent;
import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.agent.AgentStore;
import geschaeftsfuehrer.agent.BoardStore;
import geschaeftsfuehrer.agent.BoardWatcher;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunStore;

/**
 * The first page: the shift at a glance. What needs a person comes first, then what is
 * happening now, then what has happened.
 */
@Controller
public class DashboardController {

    /** Something only a person can sort out, with where to go to do it. */
    record Attention(String what, String detail, String link, String linkText) {}

    /** An agent that is due and has not started yet. */
    record Waiting(String who, String on, String why) {}

    private final RunStore runs;
    private final AgentStore agents;
    private final BoardStore board;
    private final ProjectStore projects;
    private final BoardWatcher watcher;
    private final AgentClock agentClock;
    private final Clock clock;
    private final Office office;
    private final int maxHops;

    DashboardController(RunStore runs, AgentStore agents, BoardStore board, ProjectStore projects,
            BoardWatcher watcher, AgentClock agentClock, Clock clock, Office office,
            @Value("${geschaeftsfuehrer.agents.max-hops}") int maxHops) {
        this.runs = runs;
        this.agents = agents;
        this.board = board;
        this.projects = projects;
        this.watcher = watcher;
        this.agentClock = agentClock;
        this.clock = clock;
        this.office = office;
        this.maxHops = maxHops;
    }

    @GetMapping("/")
    String dashboard(Model model) {
        List<Run> running = runs.active();
        List<Waiting> waiting = waiting();
        List<Attention> attention = attention();
        model.addAttribute("running", running);
        model.addAttribute("waiting", waiting);
        model.addAttribute("attention", attention);
        model.addAttribute("recent", runs.ended(12));
        model.addAttribute("today", runs.startedSince(
                LocalDate.now(clock).atStartOfDay(clock.getZone()).toInstant().toString()));
        model.addAttribute("hasProjects", !projects.projects().isEmpty());
        model.addAttribute("hasAgents", !office.floors().isEmpty());
        return "dashboard";
    }

    private List<Waiting> waiting() {
        List<Waiting> waiting = new ArrayList<>();
        for (BoardStore.Wake wake : board.wakes()) {
            agents.agent(wake.agentId()).ifPresent(agent -> waiting.add(new Waiting(agent.name(),
                    wake.repo() + "#" + wake.issueNumber(), "Starts when the issue has been quiet, or a slot is free.")));
        }
        for (Project project : projects.projects()) {
            for (Agent agent : agents.agentsOf(project.id())) {
                if (agentClock.isWaiting(agent.id())) {
                    waiting.add(new Waiting(agent.name(), agent.repo(), "Starts when a slot is free."));
                }
            }
        }
        return waiting;
    }

    private List<Attention> attention() {
        List<Attention> attention = new ArrayList<>();
        for (BoardStore.Stuck stuck : board.stuck(maxHops)) {
            attention.add(new Attention("Agents could not settle " + stuck.issue(),
                    "They passed it between them " + maxHops + " times. It waits where it is until you comment or move it.",
                    stuck.issueUrl(), "Open the issue"));
        }
        for (Agent agent : agents.gaveUp()) {
            attention.add(new Attention(agent.name() + " switched itself off", agent.disabledReason(),
                    "/projects/" + agent.projectId() + "/agents", "See the agent"));
        }
        for (Project project : projects.projects()) {
            watcher.problem(project.id()).ifPresent(problem -> attention.add(new Attention(
                    "The board of " + project.name() + " cannot be read", problem,
                    "/projects/" + project.id() + "/settings", "Open settings")));
        }
        return attention;
    }
}
