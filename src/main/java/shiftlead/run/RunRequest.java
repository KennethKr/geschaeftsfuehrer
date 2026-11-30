package shiftlead.run;

import shiftlead.github.Issue;
import shiftlead.github.RepoRef;

/**
 * Everything needed to start a run. The start form builds one today; agents will build
 * the same thing, so nothing about starting a run lives in the UI.
 *
 * @param model the model to run on, or null to leave it to the Claude CLI
 */
public record RunRequest(long projectId, long repoId, RepoRef repo, String image, String model, Target target,
        String skillName, String skillDescription, String skillInstructions, String trigger, Starter starter) {

    /**
     * Who started the run: an agent, with what it adds to its skill, or nobody in particular.
     *
     * @param extraInstructions the agent's own instructions on top of the skill's; empty when none
     */
    public record Starter(Long agentId, String agentName, String extraInstructions) {

        /** A run started by hand from the project page. */
        public static final Starter NONE = new Starter(null, null, "");
    }

    /** What a run works on. */
    public sealed interface Target {

        /** One issue: the run reads it, works on the issue's branch, and comments on it. */
        record OnIssue(Issue issue) implements Target {}

        /** A job: no issue, just the repo as it is on a branch. What it has to say, it raises as issues. */
        record OnBranch(String branch) implements Target {}
    }

    NewRun record() {
        return switch (target) {
            case Target.OnIssue onIssue -> new NewRun(projectId, repoId, onIssue.issue().number(),
                    onIssue.issue().title(), onIssue.issue().htmlUrl(), null, skillName, skillDescription,
                    skillInstructions, model, trigger, starter.agentId(), starter.agentName());
            case Target.OnBranch onBranch -> new NewRun(projectId, repoId, null, null, null, onBranch.branch(),
                    skillName, skillDescription, skillInstructions, model, trigger, starter.agentId(),
                    starter.agentName());
        };
    }
}
