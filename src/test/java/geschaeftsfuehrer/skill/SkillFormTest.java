package geschaeftsfuehrer.skill;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SkillFormTest {

    @ParameterizedTest
    @ValueSource(strings = {"triage", "triage-issues", "fix-ci-2", "a", "v2"})
    void acceptsSlugNames(String name) {
        assertThat(form(name).problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Triage", "triage issues", "triage_issues", "-triage", "triage-", "triage--issues",
            "triage/issues", "../triage", "triagé", "triage.md"})
    void rejectsNamesThatWouldNotMakeAFolderAndSlashCommand(String name) {
        assertThat(form(name).problems()).containsOnlyKeys("name");
        assertThat(form(name).problems().get("name")).contains("lowercase letters, digits and hyphens");
    }

    @Test
    void aNameCanBeAtMost64Characters() {
        assertThat(form("a".repeat(64)).problems()).isEmpty();
        assertThat(form("a".repeat(65)).problems().get("name")).contains("at most 64");
    }

    @Test
    void aDescriptionCanBeAtMost1024Characters() {
        assertThat(new SkillForm("triage", "d".repeat(1024), "Do it.").problems()).isEmpty();
        assertThat(new SkillForm("triage", "d".repeat(1025), "Do it.").problems().get("description"))
                .contains("at most 1024");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "haiku", "opus", "sonnet", "claude-sonnet-5-5", "claude-haiku-4-5-20251001", "opus[1m]", " opus "})
    void aModelIsOptionalAndMayBeAShortNameOrAFullId(String model) {
        assertThat(new SkillForm("triage", "Sorts.", "Do it.", model).problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"opus; rm -rf /", "$(whoami)", "a b", "-opus", "--model=x", "opus`id`", "x'y", "x\"y", "ü"})
    void aModelIsNeverSomethingAShellOrAnOptionParserWouldAct(String model) {
        assertThat(new SkillForm("triage", "Sorts.", "Do it.", model).problems()).containsOnlyKeys("model");
    }

    @Test
    void aModelNameCanBeAtMost100Characters() {
        assertThat(new SkillForm("triage", "Sorts.", "Do it.", "m".repeat(100)).problems()).isEmpty();
        assertThat(new SkillForm("triage", "Sorts.", "Do it.", "m".repeat(101)).problems()).containsOnlyKeys("model");
    }

    @Test
    void surroundingWhitespaceIsNotPartOfWhatWasTyped() {
        SkillForm form = new SkillForm("  triage ", " Sorts new issues. ", "\n# Triage\n\nRead the issue.\n\n");

        assertThat(form).isEqualTo(new SkillForm("triage", "Sorts new issues.", "# Triage\n\nRead the issue."));
    }

    @Test
    void windowsLineEndingsFromTheBrowserBecomePlainNewlines() {
        assertThat(new SkillForm("triage", "Sorts.", "one\r\ntwo").instructions()).isEqualTo("one\ntwo");
    }

    private static SkillForm form(String name) {
        return new SkillForm(name, "Sorts new issues.", "Read the issue.");
    }
}
