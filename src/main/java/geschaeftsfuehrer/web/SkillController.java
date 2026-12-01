package geschaeftsfuehrer.web;

import static geschaeftsfuehrer.web.Pages.existing;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import geschaeftsfuehrer.agent.AgentStore;
import geschaeftsfuehrer.skill.Skill;
import geschaeftsfuehrer.skill.SkillForm;
import geschaeftsfuehrer.skill.SkillStore;
import jakarta.servlet.http.HttpServletResponse;

@Controller
public class SkillController {

    private static final String LIBRARY = "skills";
    private static final String EDITOR = "skill";
    private static final String TO_LIBRARY = "redirect:/skills";

    private final SkillStore store;
    private final AgentStore agents;
    private final geschaeftsfuehrer.run.SessionStore sessions;

    SkillController(SkillStore store, AgentStore agents, geschaeftsfuehrer.run.SessionStore sessions) {
        this.store = store;
        this.agents = agents;
        this.sessions = sessions;
    }

    @GetMapping("/skills")
    String library(Model model) {
        model.addAttribute("skills", store.skills());
        return LIBRARY;
    }

    @GetMapping("/skills/new")
    String blank(Model model) {
        return editor(model, null, SkillForm.EMPTY, Map.of());
    }

    @PostMapping("/skills")
    String create(@RequestParam String name, @RequestParam String description, @RequestParam String instructions,
            @RequestParam(name = "model", defaultValue = "") String runsOn, Model model,
            HttpServletResponse response) {
        return save(null, new SkillForm(name, description, instructions, runsOn), store::create, model, response);
    }

    @GetMapping("/skills/{skillId}")
    String edit(@PathVariable long skillId, Model model) {
        return editor(model, skillId, existing(store.skill(skillId)).form(), Map.of());
    }

    @PostMapping("/skills/{skillId}")
    String update(@PathVariable long skillId, @RequestParam String name, @RequestParam String description,
            @RequestParam String instructions, @RequestParam(name = "model", defaultValue = "") String runsOn,
            Model model, HttpServletResponse response) {
        SkillForm before = existing(store.skill(skillId)).form();
        // A conversation begun under the old text would go on following it, so a changed text ends them.
        return save(skillId, new SkillForm(name, description, instructions, runsOn), form -> {
            boolean saved = store.update(skillId, form);
            if (saved && !(form.name().equals(before.name()) && form.description().equals(before.description())
                    && form.instructions().equals(before.instructions()))) {
                sessions.forgetOfSkill(skillId);
            }
            return saved;
        }, model, response);
    }

    @PostMapping("/skills/{skillId}/delete")
    String delete(@PathVariable long skillId, Model model, HttpServletResponse response) {
        Skill skill = existing(store.skill(skillId));
        List<String> users = agents.usingSkill(skillId);
        if (!users.isEmpty()) {
            Pages.rejected(response);
            return editor(model, skillId, skill.form(), Map.of("name",
                    "This skill is used by the agent(s) " + String.join(", ", users) + ". Change or delete them first."));
        }
        store.delete(skillId);
        return TO_LIBRARY;
    }

    /** Saves a form that has no problems and whose name is free; otherwise shows it again with the reasons. */
    private String save(Long skillId, SkillForm form, Predicate<SkillForm> saved, Model model,
            HttpServletResponse response) {
        Map<String, String> problems = form.problems();
        if (problems.isEmpty() && saved.test(form)) {
            return TO_LIBRARY;
        }
        if (problems.isEmpty()) {
            problems = Map.of("name", "There is already a skill called \"" + form.name() + "\".");
        }
        Pages.rejected(response);
        return editor(model, skillId, form, problems);
    }

    private static String editor(Model model, Long skillId, SkillForm form, Map<String, String> problems) {
        model.addAttribute("skillId", skillId);
        model.addAttribute("form", form);
        model.addAttribute("problems", problems);
        return EDITOR;
    }
}
