package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.util.UriUtils;

import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.run.RunService;

/**
 * Picking an issue up by hand: a page with one button that opens Claude on this machine, in the
 * person's own checkout, with a prompt to carry on. Agents' comments on GitHub link here, because
 * GitHub shows only http links.
 */
@Controller
class ContinueController {

    private final ProjectStore projects;

    ContinueController(ProjectStore projects) {
        this.projects = projects;
    }

    @GetMapping("/continue/{repoId}/{issue}")
    String page(@PathVariable long repoId, @PathVariable int issue, Model model) {
        Repo repo = existing(projects.repo(repoId));
        String prompt = prompt(repo, issue);
        model.addAttribute("repo", repo);
        model.addAttribute("issue", issue);
        model.addAttribute("prompt", prompt);
        model.addAttribute("claude", claude(repo.localFolder(), prompt));
        return "continue";
    }

    /**
     * What Claude is asked to do. It names the issue and where the agents' work is, and takes
     * nothing from the issue itself: what strangers wrote there must not become the person's own words.
     */
    static String prompt(Repo repo, int issue) {
        return ("Continue the work on issue #%d in %s: %s/issues/%d. Read the whole thread first with"
                + " `gh issue view %d --repo %s --comments`. The agents' work, if any, is on the branch `%s`."
                + " I'm picking this up by hand because it needs my local access.")
                .formatted(issue, repo.fullName(), repo.url(), issue, issue, repo.fullName(), RunService.branchFor(issue));
    }

    /** The link that opens Claude's desktop app with the prompt typed in, in the folder if there is one. */
    static String claude(String folder, String prompt) {
        return "claude://code/new?" + (folder == null ? "" : "folder=" + encoded(folder) + "&")
                + "q=" + encoded(prompt);
    }

    private static String encoded(String value) {
        return UriUtils.encode(value, StandardCharsets.UTF_8);
    }
}
