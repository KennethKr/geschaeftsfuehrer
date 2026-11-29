package shiftlead;

import java.util.Optional;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletResponse;
import shiftlead.github.GitHubClient;
import shiftlead.github.GitHubRepo;
import shiftlead.github.RepoLookup;
import shiftlead.github.RepoRef;

@Controller
class ProjectController {

    private static final String HOME = "home";
    private static final String PROJECT = "project";
    private static final String REPO_LIST = "project :: repos";
    private static final String REPO_STATUS = "project :: status";
    private static final String REPO_PROBLEM = "repoProblem";
    private static final String NAME_PROBLEM = "nameProblem";

    private final ProjectStore store;
    private final GitHubClient github;

    ProjectController(ProjectStore store, GitHubClient github) {
        this.store = store;
        this.github = github;
    }

    @GetMapping("/")
    String home(Model model) {
        model.addAttribute("projects", store.projects());
        return HOME;
    }

    /** A project starts from a repo and is named after it; pasting the same repo again opens that project. */
    @PostMapping("/projects")
    String createProject(@RequestParam String repo, Model model, HttpServletResponse response) {
        return withRepo(repo,
                found -> {
                    Project project = store.projectNamed(found.owner() + "/" + found.name());
                    store.linkRepo(project.id(), found);
                    return redirectTo(project);
                },
                problem -> rejected(response, model, REPO_PROBLEM, problem, home(model)));
    }

    @PostMapping("/projects/{projectId}/name")
    String renameProject(@PathVariable long projectId, @RequestParam String name, Model model,
            HttpServletResponse response) {
        Project project = existing(store.project(projectId));
        String trimmed = name.strip();
        if (trimmed.isEmpty()) {
            return rejected(response, model, NAME_PROBLEM, "A project needs a name.", repos(project, model, false));
        }
        if (!store.renameProject(projectId, trimmed)) {
            return rejected(response, model, NAME_PROBLEM,
                    "There is already a project called \"" + trimmed + "\".", repos(project, model, false));
        }
        return redirectTo(project);
    }

    @GetMapping("/projects/{projectId}")
    String project(@PathVariable long projectId, Model model) {
        return repos(existing(store.project(projectId)), model, false);
    }

    @PostMapping("/projects/{projectId}/repos")
    String addRepo(@PathVariable long projectId, @RequestParam String repo, Model model, HttpServletResponse response,
            @RequestHeader(name = "HX-Request", defaultValue = "false") boolean htmx) {
        Project project = existing(store.project(projectId));
        return withRepo(repo,
                found -> {
                    store.linkRepo(project.id(), found);
                    return repos(project, model, htmx);
                },
                problem -> rejected(response, model, REPO_PROBLEM, problem, repos(project, model, htmx)));
    }

    @DeleteMapping("/projects/{projectId}/repos/{repoId}")
    String removeRepo(@PathVariable long projectId, @PathVariable long repoId, Model model) {
        Project project = existing(store.project(projectId));
        store.unlinkRepo(projectId, repoId);
        return repos(project, model, true);
    }

    @GetMapping("/repos/{repoId}/status")
    String repoStatus(@PathVariable long repoId, Model model) {
        Repo repo = existing(store.repo(repoId));
        model.addAttribute("status", RepoStatus.of(github.getRepo(repo.ref())));
        return REPO_STATUS;
    }

    /** Turns what a person typed into a repo GitHub confirms, or into the reason it could not. */
    private String withRepo(String input, Function<GitHubRepo, String> onFound, Function<String, String> onProblem) {
        Optional<RepoRef> ref = RepoRef.parse(input);
        if (ref.isEmpty()) {
            return onProblem.apply("Enter a repo as owner/name, or paste its GitHub URL.");
        }
        RepoLookup lookup = github.getRepo(ref.get());
        return lookup instanceof RepoLookup.Found found
                ? onFound.apply(found.repo())
                : onProblem.apply(RepoStatus.of(lookup).text());
    }

    private static String redirectTo(Project project) {
        return "redirect:/projects/" + project.id();
    }

    private String repos(Project project, Model model, boolean listOnly) {
        model.addAttribute("project", project);
        model.addAttribute("repos", store.reposOf(project.id()));
        return listOnly ? REPO_LIST : PROJECT;
    }

    private static String rejected(HttpServletResponse response, Model model, String field, String message,
            String view) {
        response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
        model.addAttribute(field, message);
        return view;
    }

    private static <T> T existing(Optional<T> found) {
        return found.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
