package shiftlead;

/** A skill in the library: one SKILL.md, owned by Shiftlead and handed to each run. */
record Skill(long id, String name, String description, String instructions) {

    SkillForm form() {
        return new SkillForm(name, description, instructions);
    }
}
