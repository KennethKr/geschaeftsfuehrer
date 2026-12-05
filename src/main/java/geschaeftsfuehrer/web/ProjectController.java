package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.run.DockerSandbox;
import geschaeftsfuehrer.run.RunLimits;
import geschaeftsfuehrer.project.BaseImages;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.project.RepoStatus;
import jakarta.servlet.http.HttpServletResponse;

@Controller
public class ProjectController {

    private static final String PROJECTS = "projects";
    private static final String REPO_LIST = "project-settings :: repos";
    private static final String REPO_STATUS = "project-settings :: status";
    private static final String REPO_PROBLEM = "repoProblem";
    private static final String NAME_PROBLEM = "nameProblem";

    private static final String IMAGE_PROBLEM = "imageProblem";

    /** Docker image references, and never anything docker would read as an option. */
    private static final Pattern IMAGE = Pattern.compile("[a-z0-9][a-z0-9._/-]{0,150}(:[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?");

    private final ProjectStore store;
    private final GitHubIdentity identity;
    private final ProjectPage page;
    private final DockerSandbox sandbox;
    private final RunLimits limits;

    ProjectController(ProjectStore store, GitHubIdentity identity, ProjectPage page, DockerSandbox sandbox,
            RunLimits limits) {
        this.limits = limits;
        this.store = store;
        this.identity = identity;
        this.page = page;
        this.sandbox = sandbox;
    }

    @GetMapping("/projects")
    String projects(Model model) {
        model.addAttribute("projects", store.projects());
        return PROJECTS;
    }

    /** A project starts from a repo and is named after it; pasting the same repo again opens that project. */
    @PostMapping("/projects")
    String createProject(@RequestParam String repo, Model model, HttpServletResponse response) {
        return withRepo(identity.anyClient(), repo,
                found -> {
                    Project project = store.projectNamed(found.owner() + "/" + found.name());
                    store.linkRepo(project.id(), found);
                    suggestBaseImage(identity.anyClient(), found);
                    return redirectTo(project);
                },
                problem -> rejected(response, model, REPO_PROBLEM, problem, projects(model)));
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
        return toSettings(project);
    }

    @GetMapping("/projects/{projectId}")
    String project(@PathVariable long projectId, Model model) {
        return page.overview(existing(store.project(projectId)), model);
    }

    @GetMapping("/projects/{projectId}/settings")
    String settings(@PathVariable long projectId, Model model) {
        return page.settings(existing(store.project(projectId)), model);
    }

    /** The board as it is right now. Loaded by the overview after the page, so the page never waits for GitHub. */
    @GetMapping("/projects/{projectId}/board")
    String board(@PathVariable long projectId, Model model) {
        page.board(existing(store.project(projectId)), model);
        return "project :: board";
    }

    @PostMapping("/projects/{projectId}/repos")
    String addRepo(@PathVariable long projectId, @RequestParam String repo, Model model, HttpServletResponse response,
            @RequestHeader(name = "HX-Request", defaultValue = "false") boolean htmx) {
        Project project = existing(store.project(projectId));
        return withRepo(identity.clientFor(project), repo,
                found -> {
                    store.linkRepo(project.id(), found);
                    suggestBaseImage(identity.clientFor(project), found);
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

    /**
     * Connects the project to a Projects board, whose columns become its issue states.
     * The board has to be readable now, so a wrong address or a missing permission shows at once.
     * A blank address disconnects it.
     */
    @PostMapping("/projects/{projectId}/board")
    String connectBoard(@PathVariable long projectId, @RequestParam String board, Model model,
            HttpServletResponse response) {
        Project project = existing(store.project(projectId));
        if (board.isBlank()) {
            store.board(projectId, null);
            return toSettings(project);
        }
        Optional<BoardRef> ref = BoardRef.parse(board);
        String problem = ref.isEmpty()
                ? "Paste the board's address, such as https://github.com/orgs/acme/projects/1."
                : switch (identity.clientFor(project).boardColumns(ref.get())) {
                    case GitHubResult.Ok<java.util.List<String>> readable -> null;
                    case GitHubResult.Failed<java.util.List<String>> failed -> "Could not read the board. "
                            + failed.failure().message()
                            + " For an organisation's board the token needs Projects: Read-only under Organization permissions.";
                };
        if (problem != null) {
            model.addAttribute("typedBoard", board);
            return rejected(response, model, "boardProblem", problem, repos(project, model, false));
        }
        store.board(projectId, ref.get().url());
        return toSettings(project);
    }

    /** Gives the project a cap of its own on runs at once. Blank takes it away, leaving the overall cap. */
    @PostMapping("/projects/{projectId}/runs-at-once")
    String runsAtOnce(@PathVariable long projectId, @RequestParam String runs, Model model,
            HttpServletResponse response) {
        Project project = existing(store.project(projectId));
        Optional<Integer> allowed = RunLimits.allowed(runs);
        if (!runs.isBlank() && allowed.isEmpty()) {
            return rejected(response, model, "runsProblem",
                    "Enter a whole number from 1 to " + RunLimits.MOST + ", or leave it empty.",
                    repos(project, model, false));
        }
        limits.inProject(projectId, allowed.orElse(null));
        return toSettings(project);
    }

    /** Looks at the repo's files again and suggests the base image they point to. */
    @PostMapping("/projects/{projectId}/repos/{repoId}/suggest")
    String suggest(@PathVariable long projectId, @PathVariable long repoId, Model model) {
        Project project = existing(store.project(projectId));
        Repo repo = existing(store.repo(repoId));
        GitHubClient github = identity.clientFor(project);
        if (github.getRepo(repo.ref()) instanceof GitHubResult.Ok<GitHubRepo> found) {
            suggestBaseImage(github, found.value());
        }
        return repos(project, model, false);
    }

    /** Throws away the image built on the repo's base, so the next run builds it on the base as it is by then. */
    @PostMapping("/projects/{projectId}/repos/{repoId}/rebuild")
    String rebuild(@PathVariable long projectId, @PathVariable long repoId, Model model) {
        Project project = existing(store.project(projectId));
        Repo repo = existing(store.repo(repoId));
        sandbox.forgetImage(repo.baseImage());
        model.addAttribute("imageNote", "The image for " + repo.fullName() + " is built again on its next run.");
        return repos(project, model, false);
    }

    /** Records what the repo's files point to. A repo that cannot be read keeps what was suggested before. */
    private void suggestBaseImage(GitHubClient github, GitHubRepo repo) {
        if (github.listFiles(repo.ref(), repo.defaultBranch())
                instanceof GitHubResult.Ok<java.util.List<String>> files) {
            Optional<BaseImages.Suggestion> suggestion = BaseImages.suggest(files.value());
            store.suggestion(repo.id(), suggestion.map(BaseImages.Suggestion::image).orElse(null),
                    suggestion.map(BaseImages.Suggestion::by).orElse(null));
        }
    }

    /** Names the image a repo's runs are built on. Blank goes back to the default. */
    @PostMapping("/projects/{projectId}/repos/{repoId}/image")
    String setImage(@PathVariable long projectId, @PathVariable long repoId, @RequestParam String image, Model model,
            HttpServletResponse response,
            @RequestHeader(name = "HX-Request", defaultValue = "false") boolean htmx) {
        Project project = existing(store.project(projectId));
        existing(store.repo(repoId));
        String typed = image.strip();
        if (!typed.isEmpty() && !IMAGE.matcher(typed).matches()) {
            return rejected(response, model, IMAGE_PROBLEM,
                    "That does not look like an image name, such as maven:3-eclipse-temurin-21.", repos(project, model, htmx));
        }
        store.baseImage(repoId, typed.isEmpty() ? null : typed);
        return repos(project, model, htmx);
    }

    /** Says where the person's own checkout of a repo is, for picking an issue up by hand. Blank forgets it. */
    @PostMapping("/projects/{projectId}/repos/{repoId}/folder")
    String setFolder(@PathVariable long projectId, @PathVariable long repoId, @RequestParam String folder,
            Model model, HttpServletResponse response) {
        Project project = existing(store.project(projectId));
        existing(store.repo(repoId));
        String typed = folder.strip();
        if (!typed.isEmpty() && !(typed.startsWith("/") && Files.isDirectory(Path.of(typed)))) {
            return rejected(response, model, "folderProblem",
                    "There is no such folder on this Mac. Give its full path, such as /Users/you/code/repo.",
                    repos(project, model, false));
        }
        store.localFolder(repoId, typed.isEmpty() ? null : typed);
        return repos(project, model, false);
    }

    @GetMapping("/repos/{repoId}/status")
    String repoStatus(@PathVariable long repoId, Model model) {
        Repo repo = existing(store.repo(repoId));
        model.addAttribute("status", RepoStatus.of(identity.anyClient().getRepo(repo.ref())));
        return REPO_STATUS;
    }

    /** Turns what a person typed into a repo GitHub confirms, or into the reason it could not. */
    private static String withRepo(GitHubClient github, String input, Function<GitHubRepo, String> onFound,
            Function<String, String> onProblem) {
        Optional<RepoRef> ref = RepoRef.parse(input);
        if (ref.isEmpty()) {
            return onProblem.apply("Enter a repo as owner/name, or paste its GitHub URL.");
        }
        return switch (github.getRepo(ref.get())) {
            case GitHubResult.Ok<GitHubRepo> found -> onFound.apply(found.value());
            case GitHubResult.Failed<GitHubRepo> failed -> onProblem.apply(failed.failure().message());
        };
    }

    private static String toSettings(Project project) {
        return "redirect:/projects/" + project.id() + "/settings";
    }

    private static String redirectTo(Project project) {
        return "redirect:/projects/" + project.id();
    }

    private String repos(Project project, Model model, boolean listOnly) {
        String settings = page.settings(project, model);
        return listOnly ? REPO_LIST : settings;
    }

    private static String rejected(HttpServletResponse response, Model model, String field, String message,
            String view) {
        Pages.rejected(response);
        model.addAttribute(field, message);
        return view;
    }
}
