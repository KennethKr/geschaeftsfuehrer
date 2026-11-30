package shiftlead;

/**
 * A skill in the library: one SKILL.md, owned by Shiftlead and handed to each run.
 * {@code model} is the model its runs use, or null to leave that to the Claude CLI.
 */
record Skill(long id, String name, String description, String instructions, String model) {

    SkillForm form() {
        return new SkillForm(name, description, instructions, model == null ? "" : model);
    }
}
