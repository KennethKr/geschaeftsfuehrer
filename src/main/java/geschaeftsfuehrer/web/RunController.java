package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.util.List;
import java.util.Optional;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.util.HtmlUtils;

import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.project.RunTargets;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunLog;
import geschaeftsfuehrer.run.RunRequest;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.run.RunStore;
import geschaeftsfuehrer.skill.Skill;
import geschaeftsfuehrer.skill.SkillStore;
import jakarta.servlet.http.HttpServletResponse;

@Controller
public class RunController {

    private static final String RUN = "run";


    private final ProjectStore projects;
    private final SkillStore skills;
    private final RunStore runs;
    private final RunService service;
    private final RunLog log;
    private final GitHubIdentity identity;
    private final ProjectPage page;

    RunController(ProjectStore projects, SkillStore skills, RunStore runs, RunService service, RunLog log,
            GitHubIdentity identity, ProjectPage page) {
        this.projects = projects;
        this.skills = skills;
        this.runs = runs;
        this.service = service;
        this.log = log;
        this.identity = identity;
        this.page = page;
    }

    /**
     * "Run now": a skill on one issue, or as a job on a repo's branch when no issue is given.
     * Agents will start runs through the same {@link RunService#start}.
     */
    @PostMapping("/projects/{projectId}/runs")
    String start(@PathVariable long projectId, @RequestParam(defaultValue = "") String issue,
            @RequestParam(name = "repo", required = false) Long repoId,
            @RequestParam(defaultValue = "") String branch,
            @RequestParam(name = "skill", required = false) Long skillId,
            @RequestParam(name = "model", defaultValue = "") String runsOn,
            @RequestParam(defaultValue = "false") boolean environment, Model model,
            HttpServletResponse response) {
        Project project = existing(projects.project(projectId));
        try {
            Skill skill = RunTargets.need(Optional.ofNullable(skillId).flatMap(skills::skill), "Choose a skill.");
            List<Repo> repos = projects.reposOf(projectId);
            GitHubClient github = identity.clientFor(project);
            RunTargets.Where where = issue.isBlank()
                    ? RunTargets.onRepo(github, repoId, branch, repos)
                    : RunTargets.onIssue(github, issue, repos);
            Run run = service.start(new RunRequest(projectId, where.repo().id(), where.repo().ref(),
                    where.repo().baseImage(), RunTargets.modelFor(runsOn, skill.model()), where.target(),
                    skill.name(), skill.description(), skill.instructions(), "manual", RunRequest.Starter.byHand(environment),
                    identity.accessFor(project, where.repo().owner())));
            return "redirect:/runs/" + run.id();
        } catch (RunTargets.Rejected rejected) {
            Pages.rejected(response);
            model.addAttribute("runProblem", rejected.getMessage());
            model.addAttribute("typedIssue", issue);
            model.addAttribute("typedBranch", branch);
            model.addAttribute("typedModel", runsOn);
            return page.runs(project, model);
        }
    }

    /** A project's runs, and the form to start one by hand. */
    @GetMapping("/projects/{projectId}/runs")
    String runsOf(@PathVariable long projectId, Model model) {
        return page.runs(existing(projects.project(projectId)), model);
    }

    @GetMapping("/runs/{runId}")
    String show(@PathVariable long runId, Model model) {
        Run run = existing(runs.run(runId));
        model.addAttribute("run", run);
        model.addAttribute("filed", runs.filedBy(runId));
        model.addAttribute("around", service.around(runId));
        // A running run's log arrives over the event stream, so that nothing is shown twice.
        model.addAttribute("log", run.running() ? "" : log.read(runId));
        return RUN;
    }

    /** What the run's phone shows now, while the run has one. */
    @GetMapping(path = "/runs/{runId}/phone.png", produces = MediaType.IMAGE_PNG_VALUE)
    @org.springframework.web.bind.annotation.ResponseBody
    byte[] phoneScreen(@PathVariable long runId) {
        return existing(service.phoneScreen(runId));
    }

    /** The phone's screen as a picture for the run page, which asks for it again every two seconds. */
    @GetMapping("/runs/{runId}/phone")
    String phone(@PathVariable long runId, Model model) {
        existing(runs.run(runId));
        model.addAttribute("runId", runId);
        model.addAttribute("at", System.currentTimeMillis());
        return "run :: phone";
    }

    /** The run's log as server-sent events: everything so far, then each new entry, then "done". */
    @GetMapping(path = "/runs/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter events(@PathVariable long runId) {
        existing(runs.run(runId));
        SseEmitter emitter = new SseEmitter(0L);
        log.watch(runId, new RunLog.Watcher() {

            @Override
            public void text(String text) throws java.io.IOException {
                if (!text.isEmpty()) {
                    emitter.send(SseEmitter.event().name("log").data(HtmlUtils.htmlEscape(text)));
                }
            }

            @Override
            public void done() throws java.io.IOException {
                emitter.send(SseEmitter.event().name("done").data("done"));
                emitter.complete();
            }
        });
        return emitter;
    }

    @PostMapping("/runs/{runId}/stop")
    String stop(@PathVariable long runId) {
        existing(runs.run(runId));
        service.requestStop(runId);
        return "redirect:/runs/" + runId;
    }

}
