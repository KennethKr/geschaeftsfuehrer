package geschaeftsfuehrer.run;

import java.util.Optional;

import geschaeftsfuehrer.run.DockerSandbox.End;
import geschaeftsfuehrer.run.DockerSandbox.Exit;
import geschaeftsfuehrer.run.DockerSandbox.Limits;

/** How the agent's part of a run ended. Only {@link RunStatus#SUCCEEDED} lets anything out to GitHub. */
public record Verdict(RunStatus status, String detail) {

    static Verdict of(Exit exit, Optional<AgentEvent.Outcome> outcome, Limits limits) {
        if (exit.end() == End.STOPPED) {
            return new Verdict(RunStatus.STOPPED, "Stopped by hand. Nothing was sent to GitHub.");
        }
        if (exit.end() == End.TIMED_OUT) {
            return new Verdict(RunStatus.TIMED_OUT, "Stopped after running for more than "
                    + limits.total().toMinutes() + " minutes. Nothing was sent to GitHub.");
        }
        if (exit.end() == End.WENT_SILENT) {
            return new Verdict(RunStatus.TIMED_OUT, "Stopped after " + limits.silence().toMinutes()
                    + " minutes without a sign of life. Nothing was sent to GitHub.");
        }
        if (outcome.isEmpty()) {
            return new Verdict(RunStatus.FAILED,
                    "The agent ended without a result (exit code " + exit.exitCode() + ").");
        }
        if (!outcome.get().ok()) {
            return new Verdict(RunStatus.FAILED, "The agent reported an error: " + outcome.get().text());
        }
        return new Verdict(RunStatus.SUCCEEDED, null);
    }
}
