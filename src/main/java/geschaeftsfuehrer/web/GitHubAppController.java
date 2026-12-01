package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import geschaeftsfuehrer.github.GitHubAppClient;
import geschaeftsfuehrer.github.GitHubAppClient.CreatedApp;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.project.GitHubAppStore;
import geschaeftsfuehrer.project.GitHubAppStore.App;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.secrets.Unguessable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Creates a private GitHub App for an organisation in one go, using GitHub's own flow for it:
 * the browser is sent to GitHub with the app's definition filled in, and GitHub sends it back
 * twice, once with a code to exchange for the app and its key, and once after installing it.
 */
@Controller
public class GitHubAppController {

    /** A creation that has been started: which project asked, for which organisation. */
    private record Pending(long projectId, String owner) {}

    private final ProjectStore projects;
    private final GitHubAppStore apps;
    private final GitHubIdentity identity;
    private final GitHubAppClient appClient;
    private final ProjectPage page;
    private final Clock clock;
    private final String webUrl;

    /** By the unguessable value sent along to GitHub and expected back, so a stray callback is refused. */
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    GitHubAppController(ProjectStore projects, GitHubAppStore apps, GitHubIdentity identity,
            GitHubAppClient appClient, ProjectPage page, Clock clock,
            @Value("${geschaeftsfuehrer.github.web-url}") String webUrl) {
        this.projects = projects;
        this.apps = apps;
        this.identity = identity;
        this.appClient = appClient;
        this.page = page;
        this.clock = clock;
        this.webUrl = webUrl;
    }

    /** Sends the browser to GitHub to create the app, with everything filled in. */
    @PostMapping("/projects/{projectId}/github-app")
    String create(@PathVariable long projectId, @RequestParam String owner, Model model,
            HttpServletRequest request, HttpServletResponse response) {
        Project project = existing(projects.project(projectId));
        Optional<Repo> repo = projects.reposOf(projectId).stream()
                .filter(candidate -> candidate.owner().equalsIgnoreCase(owner)).findFirst();
        String problem = repo.isEmpty()
                ? "This project has no repo owned by " + owner + "."
                : switch (identity.anyClient().getRepo(repo.get().ref())) {
                    case GitHubResult.Ok<GitHubRepo> found -> found.value().organisation() ? null
                            : repo.get().owner() + " is a personal account. An app can only be created for an organisation.";
                    case GitHubResult.Failed<GitHubRepo> failed -> "Could not read " + repo.get().fullName() + ". "
                            + failed.failure().message();
                };
        if (problem != null) {
            return problemOnProject(project, problem, model, response);
        }
        String state = Unguessable.hex(16);
        pending.put(state, new Pending(projectId, repo.get().owner()));
        String here = "http://127.0.0.1:" + request.getLocalPort();
        model.addAttribute("action", webUrl + "/organizations/" + repo.get().owner() + "/settings/apps/new?state=" + state);
        model.addAttribute("manifest", manifest(repo.get().owner(), here));
        model.addAttribute("owner", repo.get().owner());
        return "github-app-create";
    }

    /** GitHub sends the browser back here once the app exists, with a code that is good once. */
    @GetMapping("/github-app/created")
    String created(@RequestParam String code, @RequestParam String state, Model model, HttpServletResponse response) {
        Pending asked = Optional.ofNullable(pending.get(state))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
        Project project = existing(projects.project(asked.projectId()));
        if (!(appClient.convert(code) instanceof GitHubResult.Ok<CreatedApp> ok)) {
            return problemOnProject(project, "GitHub did not hand over the new app. Try creating it again.", model, response);
        }
        CreatedApp created = ok.value();
        if (!created.owner().equalsIgnoreCase(asked.owner())) {
            return problemOnProject(project, "The app was created for " + created.owner() + ", not " + asked.owner()
                    + ". Delete it on GitHub and try again.", model, response);
        }
        Long botId = appClient.botId(created.slug()) instanceof GitHubResult.Ok<Long> bot ? bot.value() : null;
        apps.save(created.owner(), created.id(), created.slug(), created.htmlUrl(), botId);
        App app = apps.forOwner(created.owner()).orElseThrow();
        if (!identity.storeKey(app, created.pem())) {
            return problemOnProject(project, "The app was created, but its private key could not be stored in the"
                    + " keychain. Delete the app on GitHub and try again.", model, response);
        }
        return "redirect:" + app.installUrl() + "?state=" + state;
    }

    /** GitHub sends the browser back here after the app was installed. Where it is installed is asked of GitHub. */
    @GetMapping("/github-app/installed")
    String installed(@RequestParam(required = false) String state) {
        Pending asked = state == null ? null : pending.remove(state);
        refresh(asked == null ? apps.all() : apps.forOwner(asked.owner()).stream().toList());
        return asked == null ? "redirect:/" : "redirect:/projects/" + asked.projectId() + "/settings";
    }

    /** Asks GitHub again where the project's apps are installed: for after installing or removing one by hand. */
    @PostMapping("/projects/{projectId}/github-app/check")
    String check(@PathVariable long projectId) {
        existing(projects.project(projectId));
        refresh(projects.reposOf(projectId).stream().map(Repo::owner).distinct()
                .flatMap(owner -> apps.forOwner(owner).stream()).toList());
        return "redirect:/projects/" + projectId + "/settings";
    }

    /** Chooses who the project acts as. An app is only accepted when it can see every repo of the project. */
    @PostMapping("/projects/{projectId}/identity")
    String choose(@PathVariable long projectId, @RequestParam String identity, Model model,
            HttpServletResponse response) {
        Project project = existing(projects.project(projectId));
        if (Project.APP.equals(identity)) {
            Optional<String> problem = this.identity.problemWithApp(projects.reposOf(projectId));
            if (problem.isPresent()) {
                return problemOnProject(project, problem.get(), model, response);
            }
        }
        projects.identity(projectId, Project.APP.equals(identity) ? Project.APP : Project.TOKEN);
        return "redirect:/projects/" + projectId + "/settings";
    }

    private void refresh(List<App> toCheck) {
        for (App app : toCheck) {
            identity.key(app).ifPresent(pem -> {
                if (appClient.installation(app.appId(), pem, app.owner(), clock.instant())
                        instanceof GitHubResult.Ok<Optional<Long>> found) {
                    apps.installed(app.id(), found.value().orElse(null));
                    identity.forget(app);
                }
            });
        }
    }

    private String problemOnProject(Project project, String problem, Model model, HttpServletResponse response) {
        Pages.rejected(response);
        model.addAttribute("identityProblem", problem);
        return page.settings(project, model);
    }

    /** The app's definition: private to the organisation, no webhooks, and only what Geschäftsführer uses. */
    public static String manifest(String owner, String here) {
        String name = "geschaeftsfuehrer-" + owner.toLowerCase();
        return "{\"name\":\"" + (name.length() > 34 ? name.substring(0, 34) : name) + "\","
                + "\"url\":\"" + here + "\","
                + "\"redirect_url\":\"" + here + "/github-app/created\","
                + "\"setup_url\":\"" + here + "/github-app/installed\","
                + "\"public\":false,"
                + "\"default_events\":[],"
                + "\"default_permissions\":{\"metadata\":\"read\",\"issues\":\"write\",\"contents\":\"write\","
                + "\"pull_requests\":\"write\",\"organization_projects\":\"write\"}}";
    }
}
