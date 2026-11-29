package shiftlead;

import java.util.Optional;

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
import shiftlead.github.RepoLookup;
import shiftlead.github.RepoRef;

@Controller
class ProjectController {

    private static final String HOME = "home";
    private static final String PROJECT = "project";
    private static final String REPO_LIST = "project :: repos";
    private static final String REPO_STATUS = "project :: status";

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

    @PostMapping("/projects")
    String createProject(@RequestParam String name, Model model, HttpServletResponse response) {
        String trimmed = name.strip();
        if (trimmed.isEmpty()) {
            return rejected(response, model, "A project needs a name.", home(model));
        }
        return store.createProject(trimmed)
                .map(project -> "redirect:/projects/" + project.id())
                .orElseGet(() -> rejected(response, model,
                        "There is already a project called \"" + trimmed + "\".", home(model)));
    }

    @GetMapping("/projects/{projectId}")
    String project(@PathVariable long projectId, Model model) {
        return repos(existing(store.project(projectId)), model, false);
    }

    @PostMapping("/projects/{projectId}/repos")
    String addRepo(@PathVariable long projectId, @RequestParam String repo, Model model, HttpServletResponse response,
            @RequestHeader(name = "HX-Request", defaultValue = "false") boolean htmx) {
        Project project = existing(store.project(projectId));
        Optional<String> problem = RepoRef.parse(repo)
                .map(ref -> link(project, github.getRepo(ref)))
                .orElseGet(() -> Optional.of("Enter a repo as owner/name, or paste its GitHub URL."));
        String view = repos(project, model, htmx);
        return problem.map(message -> rejected(response, model, message, view)).orElse(view);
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

    /** Links the repo if GitHub found it; otherwise says why not. */
    private Optional<String> link(Project project, RepoLookup lookup) {
        if (lookup instanceof RepoLookup.Found found) {
            store.linkRepo(project.id(), found.repo());
            return Optional.empty();
        }
        return Optional.of(RepoStatus.of(lookup).text());
    }

    private String repos(Project project, Model model, boolean listOnly) {
        model.addAttribute("project", project);
        model.addAttribute("repos", store.reposOf(project.id()));
        return listOnly ? REPO_LIST : PROJECT;
    }

    private static String rejected(HttpServletResponse response, Model model, String message, String view) {
        response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
        model.addAttribute("error", message);
        return view;
    }

    private static <T> T existing(Optional<T> found) {
        return found.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
