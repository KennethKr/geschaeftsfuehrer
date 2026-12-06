package geschaeftsfuehrer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import geschaeftsfuehrer.agent.AgentForm.Choices;

class AgentFormTest {

    static final Choices CHOICES = new Choices(Set.of(1L), Set.of(10L), Optional.of(List.of("Todo", "In progress")));
    static final Choices NO_BOARD = new Choices(Set.of(1L), Set.of(10L), Optional.empty());

    static AgentForm scheduled(String name, Long skill, Long repo, String branch, String cron) {
        return new AgentForm(name, skill, "", "", "schedule", repo, branch, cron, "");
    }

    static AgentForm onColumn(String column) {
        return new AgentForm("Triage", 1L, "", "", "state", null, "", "", column);
    }

    @Test
    void aScheduledAgentNeedsANameASkillARepoAndASchedule() {
        assertThat(scheduled("Monday sweep", 1L, 10L, "", "0 6 * * 1").problems(CHOICES)).isEmpty();
        assertThat(scheduled("  ", null, null, "", "").problems(CHOICES))
                .containsOnlyKeys("name", "skill", "repo", "cron");
    }

    @Test
    void aSkillOrRepoFromElsewhereIsNotAChoice() {
        assertThat(scheduled("Sweep", 2L, 11L, "", "@daily").problems(CHOICES)).containsOnlyKeys("skill", "repo");
    }

    @Test
    void aNameCanBeAtMostAHundredCharacters() {
        assertThat(scheduled("n".repeat(100), 1L, 10L, "", "@daily").problems(CHOICES)).isEmpty();
        assertThat(scheduled("n".repeat(101), 1L, 10L, "", "@daily").problems(CHOICES)).containsOnlyKeys("name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"main", "release/1.2", "feature-x_y.z"})
    void aBranchIsOptionalAndMustLookLikeOne(String branch) {
        assertThat(scheduled("Sweep", 1L, 10L, branch, "@daily").problems(CHOICES)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"--upload-pack=x", "a b", "a..b", "x;y"})
    void aBranchIsNeverSomethingGitWouldReadAsAnOption(String branch) {
        assertThat(scheduled("Sweep", 1L, 10L, branch, "@daily").problems(CHOICES)).containsOnlyKeys("branch");
    }

    @Test
    void aStateAgentNeedsOneOfTheBoardsColumns() {
        assertThat(onColumn("Todo").problems(CHOICES)).isEmpty();
        assertThat(onColumn("Doing").problems(CHOICES)).containsEntry("boardColumn", "Choose one of the board's columns.");
        assertThat(onColumn("").problems(CHOICES)).containsOnlyKeys("boardColumn");
    }

    @Test
    void aStateAgentNeedsABoardToBeConnected() {
        assertThat(onColumn("Todo").problems(NO_BOARD))
                .containsEntry("boardColumn", "Connect a board on the project page first.");
    }

    @Test
    void aStateAgentIgnoresScheduleFieldsAndAScheduledOneIgnoresTheColumn() {
        assertThat(new AgentForm("Triage", 1L, "", "", "state", 99L, "--bad", "nonsense", "Todo").problems(CHOICES)).isEmpty();
        assertThat(new AgentForm("Sweep", 1L, "", "", "schedule", 10L, "", "@daily", "No such column").problems(CHOICES)).isEmpty();
    }

    static AgentForm withRule(String status, String column) {
        return new AgentForm("Developer", 1L, "", "", "state", null, "", "", "Todo", "", false, false, false,
                List.of(new AgentForm.Rule(status, column)));
    }

    @Test
    void aRulesStatusCanBeAtMostSixtyCharacters() {
        assertThat(withRule("s".repeat(60), "In progress").problems(CHOICES)).isEmpty();
        assertThat(withRule("s".repeat(61), "In progress").problems(CHOICES)).containsOnlyKeys("rules");
    }

    @Test
    void aRuleIsStoredByItsStatusInLowerCaseAndEmptyRowsAreDropped() {
        AgentForm form = new AgentForm("Developer", 1L, "", "", "state", null, "", "", "Todo", "", false, false, false, List.of(
                new AgentForm.Rule(" Done ", " In progress "), new AgentForm.Rule("", " "), new AgentForm.Rule("Needs Answers", "Todo")));

        assertThat(form.rulesByStatus()).containsExactly(Map.entry("done", "In progress"), Map.entry("needs answers", "Todo"));
        assertThat(form.rule(0)).isEqualTo(new AgentForm.Rule("Done", "In progress"));
        assertThat(form.rule(1)).isEqualTo(new AgentForm.Rule("Needs Answers", "Todo"));
        assertThat(form.rule(2)).isEqualTo(AgentForm.Rule.NONE);
    }

    @Test
    void anAgentIsOneKindOrTheOther() {
        assertThat(new AgentForm("X", 1L, "", "", "", 10L, "", "@daily", "Todo").problems(CHOICES)).containsOnlyKeys("kind");
        assertThat(new AgentForm("X", 1L, "", "", "both", 10L, "", "@daily", "Todo").problems(CHOICES)).containsOnlyKeys("kind");
    }

    @Test
    void theModelAndExtraInstructionsAreOptionalButBounded() {
        assertThat(new AgentForm("Sweep", 1L, "Only payments.", "opus", "schedule", 10L, "", "@daily", "").problems(CHOICES)).isEmpty();
        assertThat(new AgentForm("Sweep", 1L, "", "$(whoami)", "schedule", 10L, "", "@daily", "").problems(CHOICES))
                .containsOnlyKeys("model");
        assertThat(new AgentForm("Sweep", 1L, "x".repeat(10_000), "", "schedule", 10L, "", "@daily", "").problems(CHOICES)).isEmpty();
        assertThat(new AgentForm("Sweep", 1L, "x".repeat(10_001), "", "schedule", 10L, "", "@daily", "").problems(CHOICES))
                .containsOnlyKeys("instructions");
    }

    @Test
    void surroundingWhitespaceIsNotPartOfWhatWasTyped() {
        assertThat(new AgentForm(" Sweep ", 1L, "\r\n Only payments.\r\nAnd refunds. ", " opus ", " schedule ", 10L, " main ", " @daily ", " Todo "))
                .isEqualTo(new AgentForm("Sweep", 1L, "Only payments.\nAnd refunds.", "opus", "schedule", 10L, "main", "@daily", "Todo"));
    }
}
