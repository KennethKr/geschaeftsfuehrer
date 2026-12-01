package geschaeftsfuehrer.skill;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import geschaeftsfuehrer.run.ModelName;

/** A skill as a person typed it. Check {@link #problems()} before trusting it. An empty model means none. */
public record SkillForm(String name, String description, String instructions, String model) {

    public static final SkillForm EMPTY = new SkillForm("", "", "", "");

    /** A name is also a folder and a slash command, so it has to be a slug. */
    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    private static final int MAX_NAME = 64;
    private static final int MAX_DESCRIPTION = 1024;

    public SkillForm {
        name = name.strip();
        description = description.strip();
        instructions = instructions.replace("\r\n", "\n").strip();
        model = model.strip();
    }

    public SkillForm(String name, String description, String instructions) {
        this(name, description, instructions, "");
    }

    /** The model to store: null when none was chosen. */
    String modelOrNull() {
        return model.isEmpty() ? null : model;
    }

    /** What is wrong, by field. Empty when the skill can be saved. */
    public Map<String, String> problems() {
        Map<String, String> problems = new LinkedHashMap<>();
        nameProblem().ifPresent(problem -> problems.put("name", problem));
        descriptionProblem().ifPresent(problem -> problems.put("description", problem));
        if (instructions.isEmpty()) {
            problems.put("instructions", "A skill needs instructions.");
        }
        if (!model.isEmpty() && !ModelName.valid(model)) {
            problems.put("model", ModelName.PROBLEM);
        }
        return problems;
    }

    private Optional<String> nameProblem() {
        if (name.isEmpty()) {
            return Optional.of("A skill needs a name.");
        }
        if (name.length() > MAX_NAME) {
            return Optional.of("A name can be at most " + MAX_NAME + " characters.");
        }
        return SLUG.matcher(name).matches()
                ? Optional.empty()
                : Optional.of("Use lowercase letters, digits and hyphens, such as triage-issues.");
    }

    private Optional<String> descriptionProblem() {
        if (description.isEmpty()) {
            return Optional.of("A skill needs a description.");
        }
        if (description.length() > MAX_DESCRIPTION) {
            return Optional.of("A description can be at most " + MAX_DESCRIPTION + " characters.");
        }
        return description.contains("\n") || description.contains("\r")
                ? Optional.of("Keep the description to one line.")
                : Optional.empty();
    }
}
