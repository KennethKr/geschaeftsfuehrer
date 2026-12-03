package geschaeftsfuehrer.web;

import java.util.Optional;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import geschaeftsfuehrer.run.RunLimits;
import jakarta.servlet.http.HttpServletResponse;

/** What a person can change about the whole of Geschäftsführer, as opposed to one project. */
@Controller
class SettingsController {

    private static final String PAGE = "settings";

    private final RunLimits limits;

    SettingsController(RunLimits limits) {
        this.limits = limits;
    }

    @GetMapping("/settings")
    String settings(Model model) {
        model.addAttribute("runs", limits.atOnce());
        model.addAttribute("most", RunLimits.MOST);
        return PAGE;
    }

    /** Sets how many runs may go at once. It counts from the next time an agent is due to start. */
    @PostMapping("/settings/runs-at-once")
    String runsAtOnce(@RequestParam String runs, Model model, HttpServletResponse response) {
        Optional<Integer> allowed = RunLimits.allowed(runs);
        if (allowed.isEmpty()) {
            Pages.rejected(response);
            model.addAttribute("problem", "Enter a whole number from 1 to " + RunLimits.MOST + ".");
            return settings(model);
        }
        limits.atOnce(allowed.get());
        return "redirect:/settings";
    }
}
