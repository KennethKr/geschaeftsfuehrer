package geschaeftsfuehrer.skill;

/**
 * A skill in the library: one SKILL.md, owned by Geschäftsführer and handed to each run.
 * {@code model} is the model its runs use, or null to leave that to the Claude CLI.
 */
public record Skill(long id, String name, String description, String instructions, String model) {

    public SkillForm form() {
        return new SkillForm(name, description, instructions, model == null ? "" : model);
    }
}
