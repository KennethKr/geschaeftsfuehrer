package shiftlead;

import static shiftlead.Pages.existing;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.util.HtmlUtils;

import jakarta.servlet.http.HttpServletResponse;
import shiftlead.github.GitHubClient;
import shiftlead.github.GitHubRepo;
import shiftlead.github.GitHubResult;
import shiftlead.github.Issue;
import shiftlead.github.IssueRef;
import shiftlead.run.ModelName;
import shiftlead.run.Run;
import shiftlead.run.RunLog;
import shiftlead.run.RunRequest;
import shiftlead.run.RunRequest.Target;
import shiftlead.run.RunService;
import shiftlead.run.RunStore;

@Controller
class RunController {

    private static final String RUN = "run";

    /** Branch names git accepts, and never anything git would read as an option. */
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,200}");

    /** A start form sent back for correction. The message is what the person is told. */
    private static final class Rejected extends RuntimeException {

        Rejected(String message) {
            super(message);
        }
    }

    private final ProjectStore projects;
    private final SkillStore skills;
    private final RunStore runs;
    private final RunService service;
    private final RunLog log;
    private final GitHubClient github;
    private final ProjectPage page;

    RunController(ProjectStore projects, SkillStore skills, RunStore runs, RunService service, RunLog log,
            GitHubClient github, ProjectPage page) {
        this.projects = projects;
        this.skills = skills;
        this.runs = runs;
        this.service = service;
        this.log = log;
        this.github = github;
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
            @RequestParam(name = "model", defaultValue = "") String runsOn, Model model,
            HttpServletResponse response) {
        Project project = existing(projects.project(projectId));
        try {
            Skill skill = need(Optional.ofNullable(skillId).flatMap(skills::skill), "Choose a skill.");
            List<Repo> repos = projects.reposOf(projectId);
            Where where = issue.isBlank() ? onRepo(repoId, branch, repos) : onIssue(issue, repos);
            Run run = service.start(new RunRequest(projectId, where.repo().id(), where.repo().ref(),
                    where.repo().imageOrDefault(), modelFor(runsOn, skill), where.target(), skill.name(),
                    skill.description(), skill.instructions(), "manual"));
            return "redirect:/runs/" + run.id();
        } catch (Rejected rejected) {
            Pages.rejected(response);
            model.addAttribute("runProblem", rejected.getMessage());
            model.addAttribute("typedIssue", issue);
            model.addAttribute("typedBranch", branch);
            model.addAttribute("typedModel", runsOn);
            page.fill(project, model);
            return ProjectPage.VIEW;
        }
    }

    @GetMapping("/runs/{runId}")
    String show(@PathVariable long runId, Model model) {
        Run run = existing(runs.run(runId));
        model.addAttribute("run", run);
        model.addAttribute("filed", runs.filedBy(runId));
        // A running run's log arrives over the event stream, so that nothing is shown twice.
        model.addAttribute("log", run.running() ? "" : log.read(runId));
        return RUN;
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

    /** The model chosen for this run, or else the skill's; null leaves it to the CLI. */
    private static String modelFor(String typed, Skill skill) {
        String chosen = typed.strip();
        if (chosen.isEmpty()) {
            return skill.model();
        }
        if (!ModelName.valid(chosen)) {
            throw new Rejected(ModelName.PROBLEM);
        }
        return chosen;
    }

    /** Which repo a run is on, and what it works on there. */
    private record Where(Repo repo, Target target) {}

    private Where onIssue(String typed, List<Repo> repos) {
        IssueRef ref = need(IssueRef.parse(typed),
                "Enter an issue as its GitHub URL, as owner/name#12, or as a number.");
        Repo repo = repoOf(ref, repos);
        return new Where(repo, new Target.OnIssue(issue(repo, ref.number())));
    }

    /** A job: the chosen repo, on the branch given or its default branch. */
    private Where onRepo(Long repoId, String typedBranch, List<Repo> repos) {
        Repo repo = repoId == null && repos.size() == 1
                ? repos.get(0)
                : need(repos.stream().filter(candidate -> Long.valueOf(candidate.id()).equals(repoId)).findFirst(),
                        "Paste an issue URL, or choose a repo to run on.");
        String branch = typedBranch.strip();
        if (branch.isEmpty()) {
            branch = switch (github.getRepo(repo.ref())) {
                case GitHubResult.Ok<GitHubRepo> found -> found.value().defaultBranch();
                case GitHubResult.Failed<GitHubRepo> failed ->
                        throw new Rejected("Could not read " + repo.fullName() + ". " + failed.failure().message());
            };
        } else if (!BRANCH.matcher(branch).matches() || branch.contains("..")) {
            throw new Rejected("That does not look like a branch name.");
        }
        return new Where(repo, new Target.OnBranch(branch));
    }

    /** The project's repo the issue belongs to. A bare number only works when there is no doubt which repo. */
    private static Repo repoOf(IssueRef ref, List<Repo> repos) {
        if (ref.repo().isPresent()) {
            String named = ref.repo().get().owner() + "/" + ref.repo().get().name();
            return need(repos.stream().filter(repo -> repo.fullName().equalsIgnoreCase(named)).findFirst(),
                    named + " is not one of this project's repos.");
        }
        if (repos.size() != 1) {
            throw new Rejected(repos.isEmpty()
                    ? "Add a repo to the project first."
                    : "This project has several repos, so paste the issue's URL.");
        }
        return repos.get(0);
    }

    private Issue issue(Repo repo, int number) {
        Issue issue = switch (github.getIssue(repo.ref(), number)) {
            case GitHubResult.Ok<Issue> found -> found.value();
            case GitHubResult.Failed<Issue> failed ->
                    throw new Rejected("Could not read " + repo.fullName() + "#" + number + ". " + failed.failure().message());
        };
        if (issue.isPullRequest()) {
            throw new Rejected(repo.fullName() + "#" + number + " is a pull request, not an issue.");
        }
        return issue;
    }

    private static <T> T need(Optional<T> wanted, String otherwise) {
        return wanted.orElseThrow(() -> new Rejected(otherwise));
    }
}
