package shiftlead;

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

    ProjectPage(ProjectStore projects, SkillStore skills, RunStore runs) {
        this.projects = projects;
        this.skills = skills;
        this.runs = runs;
    }

    void fill(Project project, Model model) {
        model.addAttribute("project", project);
        model.addAttribute("repos", projects.reposOf(project.id()));
        model.addAttribute("skills", skills.skills());
        model.addAttribute("runs", runs.runsOf(project.id()));
    }
}
