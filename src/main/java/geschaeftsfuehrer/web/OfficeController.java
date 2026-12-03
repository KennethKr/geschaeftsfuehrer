package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;

/** The office: a project's agents as figures in rooms, and every project as a floor of one building. */
@Controller
class OfficeController {

    private final ProjectStore projects;
    private final Office office;
    private final OfficeFeed feed;
    private final ProjectPage page;

    OfficeController(ProjectStore projects, Office office, OfficeFeed feed, ProjectPage page) {
        this.projects = projects;
        this.office = office;
        this.feed = feed;
        this.page = page;
    }

    /** The office on a page of its own, for a second screen. */
    @GetMapping("/projects/{projectId}/office")
    String office(@PathVariable long projectId, Model model) {
        Project project = existing(projects.project(projectId));
        model.addAttribute("project", project);
        model.addAttribute("scene", office.of(projectId));
        return "office";
    }

    @GetMapping("/projects/{projectId}/office/figures")
    @ResponseBody
    Office.Scene figures(@PathVariable long projectId) {
        existing(projects.project(projectId));
        return office.of(projectId);
    }

    /** The board on the office's wall: the project's real columns and the issues in them. */
    @GetMapping("/projects/{projectId}/office/board")
    @ResponseBody
    List<ProjectPage.Column> board(@PathVariable long projectId) {
        return page.wall(existing(projects.project(projectId)));
    }

    @GetMapping(path = "/projects/{projectId}/office/feed", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter feed(@PathVariable long projectId) {
        existing(projects.project(projectId));
        return feed.ofProject(projectId);
    }

    @GetMapping("/office/floors")
    @ResponseBody
    List<Office.Floor> floors() {
        return office.floors();
    }

    @GetMapping(path = "/office/feed", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter building() {
        return feed.ofBuilding();
    }
}
