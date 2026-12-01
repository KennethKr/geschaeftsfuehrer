package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillFileTest {

    @Test
    void rendersAClaudeCodeSkillWithItsHeader() {
        assertThat(SkillFile.render("triage", "Sorts new issues.", "# Triage\n\nRead the issue."))
                .isEqualTo("---\nname: triage\ndescription: \"Sorts new issues.\"\n---\n\n# Triage\n\nRead the issue.\n");
    }

    @Test
    void aDescriptionCannotBreakOutOfTheHeader() {
        assertThat(SkillFile.render("triage", "Say \"hi\": use C:\\tmp # not a comment", "Body."))
                .contains("description: \"Say \\\"hi\\\": use C:\\\\tmp # not a comment\"\n---\n");
    }

    @Test
    void writesTheSkillWhereClaudeCodeLooksForIt(@TempDir Path skills) throws Exception {
        SkillFile.write(skills, "triage", "Sorts new issues.", "Read the issue.");

        assertThat(Files.readString(skills.resolve("triage/SKILL.md")))
                .isEqualTo(SkillFile.render("triage", "Sorts new issues.", "Read the issue."));
    }
}
