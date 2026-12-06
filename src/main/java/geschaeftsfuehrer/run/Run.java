package geschaeftsfuehrer.run;

/**
 * One execution of a skill, as recorded: on an issue, or as a job on a branch.
 * The issue fields are null for a job; {@code targetBranch} is null for a run on an issue.
 */
public record Run(long id, long projectId, long repoId, String repo, Integer issueNumber, String issueTitle,
        String issueUrl, String targetBranch, String skillName, String skillDescription, String skillInstructions,
        String model, String trigger, RunStatus status, String detail, String result, String commentUrl, String pullRequestUrl,
        String branch, String startedAt, String finishedAt, Long agentId, String agentName, String actedAs, String memory,
        boolean environmentFailed) {

    /** Who started it, in words: the agent's name, or how it was started. */
    public String startedBy() {
        return agentName == null ? trigger : agentName + " (" + trigger + ")";
    }

    public boolean running() {
        return status == RunStatus.RUNNING;
    }

    public boolean job() {
        return issueNumber == null;
    }

    /** {@code owner/name#12} for an issue, {@code owner/name@main} for a job. */
    public String target() {
        return job() ? repo + "@" + targetBranch : repo + "#" + issueNumber;
    }
}
