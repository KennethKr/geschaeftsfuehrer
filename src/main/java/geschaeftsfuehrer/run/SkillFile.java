package geschaeftsfuehrer.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Turns a skill from the library into the SKILL.md that Claude Code reads. */
public final class SkillFile {

    private SkillFile() {}

    public static String render(String name, String description, String instructions) {
        // A double-quoted YAML scalar, so nothing in the description can end the header or start a comment.
        String quoted = "\"" + description.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        return "---\nname: " + name + "\ndescription: " + quoted + "\n---\n\n" + instructions + "\n";
    }

    /** Writes {@code <skillsDir>/<name>/SKILL.md}. */
    public static void write(Path skillsDir, String name, String description, String instructions)
            throws IOException {
        Path folder = Files.createDirectories(skillsDir.resolve(name));
        Files.writeString(folder.resolve("SKILL.md"), render(name, description, instructions));
    }
}
