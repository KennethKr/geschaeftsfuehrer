package shiftlead;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

import shiftlead.run.RunStore;

/** What the project page shows, whichever controller ends up rendering it. */
@Component
class ProjectPage {

    static final String VIEW = "project";

    private final ProjectStore projects;
    private final SkillStore skills;
    private final RunStore runs;
    private final GitHubAppStore apps;
    private final GitHubIdentity identity;

    /** An account that owns repos of the project, and its GitHub App if it has one. */
    record Owner(String name, GitHubAppStore.App app) {}

    ProjectPage(ProjectStore projects, SkillStore skills, RunStore runs, GitHubAppStore apps, GitHubIdentity identity) {
        this.projects = projects;
        this.skills = skills;
        this.runs = runs;
        this.apps = apps;
        this.identity = identity;
    }

    void fill(Project project, Model model) {
        model.addAttribute("project", project);
        List<Repo> repos = projects.reposOf(project.id());
        model.addAttribute("repos", repos);
        model.addAttribute("actsAs", identity.describe(project, repos));
        model.addAttribute("owners", repos.stream().map(Repo::owner).distinct()
                .map(owner -> new Owner(owner, apps.forOwner(owner).orElse(null))).toList());
        model.addAttribute("skills", skills.skills());
        model.addAttribute("runs", runs.runsOf(project.id()));
    }
}
