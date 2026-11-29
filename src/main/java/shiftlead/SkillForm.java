package shiftlead;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** A skill as a person typed it. Check {@link #problems()} before trusting it. */
record SkillForm(String name, String description, String instructions) {

    static final SkillForm EMPTY = new SkillForm("", "", "");

    /** A name is also a folder and a slash command, so it has to be a slug. */
    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    private static final int MAX_NAME = 64;
    private static final int MAX_DESCRIPTION = 1024;

    SkillForm {
        name = name.strip();
        description = description.strip();
        instructions = instructions.replace("\r\n", "\n").strip();
    }

    /** What is wrong, by field. Empty when the skill can be saved. */
    Map<String, String> problems() {
        Map<String, String> problems = new LinkedHashMap<>();
        if (name.isEmpty()) {
            problems.put("name", "A skill needs a name.");
        } else if (name.length() > MAX_NAME) {
            problems.put("name", "A name can be at most " + MAX_NAME + " characters.");
        } else if (!SLUG.matcher(name).matches()) {
            problems.put("name", "Use lowercase letters, digits and hyphens, such as triage-issues.");
        }
        if (description.isEmpty()) {
            problems.put("description", "A skill needs a description.");
        } else if (description.length() > MAX_DESCRIPTION) {
            problems.put("description", "A description can be at most " + MAX_DESCRIPTION + " characters.");
        } else if (description.contains("\n") || description.contains("\r")) {
            problems.put("description", "Keep the description to one line.");
        }
        if (instructions.isEmpty()) {
            problems.put("instructions", "A skill needs instructions.");
        }
        return problems;
    }
}
