package shiftlead;

import static shiftlead.Pages.existing;

import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletResponse;
import shiftlead.github.BoardRef;
import shiftlead.github.GitHubClient;
import shiftlead.github.GitHubResult;
import shiftlead.run.Run;
import shiftlead.run.RunStore;

@Controller
class AgentController {

    private static final String LIST = "agents";
    private static final String EDITOR = "agent";

    /**
     * One line of the agents list: the agent and what there is to say about it right now.
     *
     * @param inColumn how many issues sit in the agent's column; 0 for a scheduled agent
     */
    record Row(Agent agent, String when, String next, Run last, boolean waiting, int inColumn) {}

    private final ProjectStore projects;
    private final SkillStore skills;
    private final AgentStore agents;
    private final RunStore runs;
    private final AgentStarter starter;
    private final AgentClock agentClock;
    private final GitHubClient github;
    private final BoardStore board;
    private final BoardWatcher watcher;
    private final Clock clock;

    AgentController(ProjectStore projects, SkillStore skills, AgentStore agents, RunStore runs, AgentStarter starter,
            AgentClock agentClock, GitHubClient github, BoardStore board, BoardWatcher watcher, Clock clock) {
        this.projects = projects;
        this.skills = skills;
        this.agents = agents;
        this.runs = runs;
        this.starter = starter;
        this.agentClock = agentClock;
        this.github = github;
        this.board = board;
        this.watcher = watcher;
        this.clock = clock;
    }

    /** The trail: what Shiftlead noticed on the board and in comments, and what it did about it. */
    @GetMapping("/projects/{projectId}/activity")
    String activity(@PathVariable long projectId, Model model) {
        Project project = existing(projects.project(projectId));
        model.addAttribute("project", project);
        model.addAttribute("events", board.events(projectId));
        model.addAttribute("problem", watcher.problem(projectId).orElse(null));
        return "activity";
    }

    /** Runs a column agent on every issue already in its column, two at a time. */
    @PostMapping("/agents/{agentId}/run-all")
    String runAll(@PathVariable long agentId) {
        Agent agent = existing(agents.agent(agentId));
        if (!agent.scheduled()) {
            Instant now = clock.instant();
            for (BoardStore.Item item : board.itemsIn(agent.projectId(), agent.boardColumn())) {
                board.record(agent.projectId(), item.repoId(), item.issueNumber(), BoardWatcher.ALL,
                                item.itemId() + "|" + now, "Asked to run " + agent.name() + " on the whole column",
                                now.toString(), "")
                        .ifPresent(event -> board.wakeNow(event, agent, item.repoId(), item.issueNumber(), now));
            }
            watcher.startDue(now);
        }
        return toList(agent.projectId());
    }

    @GetMapping("/projects/{projectId}/agents")
    String list(@PathVariable long projectId, Model model) {
        return list(existing(projects.project(projectId)), AgentForm.EMPTY, Map.of(), model);
    }

    @PostMapping("/projects/{projectId}/agents")
    String create(@PathVariable long projectId, @RequestParam MultiValueMap<String, String> typed, Model model,
            HttpServletResponse response) {
        Project project = existing(projects.project(projectId));
        AgentForm form = form(typed);
        Map<String, String> problems = save(project, null, form,
                saved -> agents.create(projectId, saved, clock.instant()));
        if (problems.isEmpty()) {
            return toList(projectId);
        }
        Pages.rejected(response);
        return list(project, form, problems, model);
    }

    @GetMapping("/agents/{agentId}")
    String edit(@PathVariable long agentId, Model model) {
        Agent agent = existing(agents.agent(agentId));
        return editor(agent, agent.form().withRules(board.rules(agentId)), Map.of(), model);
    }

    @PostMapping("/agents/{agentId}")
    String update(@PathVariable long agentId, @RequestParam MultiValueMap<String, String> typed, Model model,
            HttpServletResponse response) {
        Agent agent = existing(agents.agent(agentId));
        AgentForm form = form(typed);
        Map<String, String> problems = save(existing(projects.project(agent.projectId())), agent, form,
                saved -> agents.update(agentId, saved, clock.instant()));
        if (problems.isEmpty()) {
            return toList(agent.projectId());
        }
        Pages.rejected(response);
        return editor(agent, form, problems, model);
    }

    @PostMapping("/agents/{agentId}/delete")
    String delete(@PathVariable long agentId) {
        Agent agent = existing(agents.agent(agentId));
        agents.delete(agentId);
        return toList(agent.projectId());
    }

    /** Switches an agent on or off. Switching it on forgives the failures that switched it off. */
    @PostMapping("/agents/{agentId}/enabled")
    String enable(@PathVariable long agentId, @RequestParam boolean enabled) {
        Agent agent = existing(agents.agent(agentId));
        agents.enable(agentId, enabled, clock.instant());
        return toList(agent.projectId());
    }

    /** Runs the agent now with its own settings, whether it is switched on or not. */
    @PostMapping("/agents/{agentId}/run")
    String runNow(@PathVariable long agentId, @RequestParam(defaultValue = "") String issue, Model model,
            HttpServletResponse response) {
        Agent agent = existing(agents.agent(agentId));
        try {
            Run run = agent.scheduled() ? starter.startJob(agent, "manual") : starter.startOnIssue(agent, issue, "manual");
            return "redirect:/runs/" + run.id();
        } catch (RunTargets.Rejected rejected) {
            Pages.rejected(response);
            model.addAttribute("runProblem", rejected.getMessage());
            model.addAttribute("problemAgent", agentId);
            return list(existing(projects.project(agent.projectId())), AgentForm.EMPTY, Map.of(), model);
        }
    }

    private static AgentForm form(MultiValueMap<String, String> typed) {
        List<String> statuses = typed.getOrDefault("ruleStatus", List.of());
        List<String> columns = typed.getOrDefault("ruleColumn", List.of());
        List<AgentForm.Rule> rules = new ArrayList<>();
        for (int row = 0; row < Math.min(statuses.size(), AgentForm.RULE_ROWS); row++) {
            rules.add(new AgentForm.Rule(statuses.get(row), row < columns.size() ? columns.get(row) : ""));
        }
        return new AgentForm(one(typed, "name"), id(typed.getFirst("skill")), one(typed, "instructions"),
                one(typed, "model"), one(typed, "kind"), id(typed.getFirst("repo")), one(typed, "branch"),
                one(typed, "cron"), one(typed, "boardColumn"), rules);
    }

    private static String one(MultiValueMap<String, String> typed, String field) {
        String value = typed.getFirst(field);
        return value == null ? "" : value;
    }

    private static Long id(String typed) {
        try {
            return typed == null || typed.isBlank() ? null : Long.valueOf(typed.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Saves a form that has no problems and whose name is free, with its rules; otherwise answers what is wrong.
     *
     * @param editing the agent being changed, or null for a new one
     */
    private Map<String, String> save(Project project, Agent editing, AgentForm form, Predicate<AgentForm> saved) {
        Map<String, String> problems = form.problems(choices(project, editing));
        if (!problems.isEmpty()) {
            return problems;
        }
        if (!saved.test(form)) {
            return Map.of("name", "This project already has an agent called \"" + form.name() + "\".");
        }
        agents.named(project.id(), form.name()).ifPresent(agent ->
                board.rules(agent.id(), form.scheduled() ? Map.of() : form.rulesByStatus()));
        return Map.of();
    }

    private AgentForm.Choices choices(Project project, Agent editing) {
        Set<Long> skillIds = skills.skills().stream().map(Skill::id).collect(Collectors.toSet());
        Set<Long> repoIds = projects.reposOf(project.id()).stream().map(Repo::id).collect(Collectors.toSet());
        Set<String> taken = agents.agentsOf(project.id()).stream()
                .filter(other -> !other.scheduled() && (editing == null || other.id() != editing.id()))
                .map(Agent::boardColumn).collect(Collectors.toSet());
        return new AgentForm.Choices(skillIds, repoIds, columns(project).map(Columns::names), taken);
    }

    /** The board's columns, or why they could not be read. Empty when the project has no board. */
    record Columns(List<String> names, String problem) {}

    private Optional<Columns> columns(Project project) {
        return Optional.ofNullable(project.boardUrl()).flatMap(BoardRef::parse).map(board ->
                switch (github.boardColumns(board)) {
                    case GitHubResult.Ok<List<String>> ok -> new Columns(ok.value(), null);
                    case GitHubResult.Failed<List<String>> failed ->
                            new Columns(List.of(), "Could not read the board. " + failed.failure().message());
                });
    }

    private String list(Project project, AgentForm form, Map<String, String> problems, Model model) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        model.addAttribute("rows", agents.agentsOf(project.id()).stream().map(agent -> row(agent, now)).toList());
        return editing(project, null, form, problems, model, LIST);
    }

    private String editor(Agent agent, AgentForm form, Map<String, String> problems, Model model) {
        return editing(existing(projects.project(agent.projectId())), agent, form, problems, model, EDITOR);
    }

    private String editing(Project project, Agent agent, AgentForm form, Map<String, String> problems, Model model,
            String view) {
        model.addAttribute("project", project);
        model.addAttribute("agent", agent);
        model.addAttribute("form", form);
        model.addAttribute("problems", problems);
        model.addAttribute("skills", skills.skills());
        model.addAttribute("repos", projects.reposOf(project.id()));
        model.addAttribute("columns", columns(project).orElse(null));
        model.addAttribute("upcoming", AgentSchedule.parse(form.cron())
                .map(cron -> AgentSchedule.next(cron, ZonedDateTime.now(clock), 3).stream()
                        .map(AgentSchedule::inWords).toList())
                .orElse(List.of()));
        return view;
    }

    private Row row(Agent agent, ZonedDateTime now) {
        String when = agent.scheduled()
                ? agent.cron() + " on " + agent.repo() + (agent.branch() == null ? "" : "@" + agent.branch())
                : "issues in \"" + agent.boardColumn() + "\"";
        return new Row(agent, when, status(agent, now), runs.lastOf(agent.id()).orElse(null),
                agentClock.isWaiting(agent.id()),
                agent.scheduled() ? 0 : board.itemsIn(agent.projectId(), agent.boardColumn()).size());
    }

    /** What the agent is doing, or will do next, in a few words. */
    private String status(Agent agent, ZonedDateTime now) {
        if (!agent.enabled()) {
            return "Switched off.";
        }
        if (agent.scheduled()) {
            return AgentSchedule.parse(agent.cron())
                    .flatMap(cron -> AgentSchedule.next(cron, now, 1).stream().findFirst())
                    .map(moment -> "Next: " + AgentSchedule.inWords(moment))
                    .orElse("Never comes round.");
        }
        String waitingOn = board.wakes().stream().filter(wake -> wake.agentId() == agent.id())
                .map(wake -> "#" + wake.issueNumber()).collect(Collectors.joining(", "));
        return watcher.problem(agent.projectId())
                .orElse(waitingOn.isEmpty() ? "Watching the board." : "About to run on " + waitingOn + ".");
    }

    private static String toList(long projectId) {
        return "redirect:/projects/" + projectId + "/agents";
    }
}
