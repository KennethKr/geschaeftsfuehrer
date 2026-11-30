package shiftlead.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import shiftlead.run.AgentEvent.Outcome;
import shiftlead.run.DockerSandbox.End;
import shiftlead.run.DockerSandbox.Exit;
import shiftlead.run.DockerSandbox.Limits;

class VerdictTest {

    static final Limits LIMITS = new Limits(Duration.ofMinutes(60), Duration.ofMinutes(15));
    static final Optional<Outcome> DONE = Optional.of(new Outcome(true, "Done."));

    @Test
    void aSkillsLabelStaysWithinGitHubsFiftyCharacters() {
        assertThat(RunService.skillLabel("triage")).isEqualTo("shiftlead:triage");
        assertThat(RunService.skillLabel("a".repeat(40))).isEqualTo("shiftlead:" + "a".repeat(40)).hasSize(50);
        assertThat(RunService.skillLabel("a".repeat(64))).isEqualTo("shiftlead:" + "a".repeat(40)).hasSize(50);
    }

    @Test
    void anAgentThatFinishedCleanlySucceeds() {
        assertThat(Verdict.of(new Exit(End.EXITED, 0), DONE, LIMITS)).isEqualTo(new Verdict(RunStatus.SUCCEEDED, null));
    }

    @Test
    void anAgentThatReportedAnErrorFailsWithItsWords() {
        Verdict verdict = Verdict.of(new Exit(End.EXITED, 1), Optional.of(new Outcome(false, "Failed to authenticate")), LIMITS);

        assertThat(verdict).isEqualTo(new Verdict(RunStatus.FAILED, "The agent reported an error: Failed to authenticate"));
    }

    @Test
    void anAgentThatEndedWithoutAResultFails() {
        assertThat(Verdict.of(new Exit(End.EXITED, 137), Optional.empty(), LIMITS))
                .isEqualTo(new Verdict(RunStatus.FAILED, "The agent ended without a result (exit code 137)."));
    }

    @Test
    void aStoppedRunIsStoppedEvenIfTheAgentHadAlreadyFinished() {
        Verdict verdict = Verdict.of(new Exit(End.STOPPED, 143), DONE, LIMITS);

        assertThat(verdict.status()).isEqualTo(RunStatus.STOPPED);
        assertThat(verdict.detail()).contains("Stopped by hand").contains("Nothing was sent to GitHub");
    }

    @Test
    void aRunThatTookTooLongTimedOutAndSaysTheLimit() {
        Verdict verdict = Verdict.of(new Exit(End.TIMED_OUT, 143), DONE, LIMITS);

        assertThat(verdict.status()).isEqualTo(RunStatus.TIMED_OUT);
        assertThat(verdict.detail()).contains("more than 60 minutes").contains("Nothing was sent to GitHub");
    }

    @Test
    void aRunThatWentSilentTimedOutAndSaysTheLimit() {
        Verdict verdict = Verdict.of(new Exit(End.WENT_SILENT, 143), DONE, LIMITS);

        assertThat(verdict.status()).isEqualTo(RunStatus.TIMED_OUT);
        assertThat(verdict.detail()).contains("15 minutes without a sign of life");
    }
}
