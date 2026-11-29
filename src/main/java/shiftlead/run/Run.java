package shiftlead.run;

/** One execution of a skill on an issue, as recorded. */
public record Run(long id, long projectId, long repoId, String repo, int issueNumber, String issueTitle,
        String issueUrl, String skillName, String skillDescription, String skillInstructions, String trigger,
        RunStatus status, String detail, String result, String commentUrl, String pullRequestUrl, String branch,
        String startedAt, String finishedAt) {

    public boolean running() {
        return status == RunStatus.RUNNING;
    }

    /** {@code owner/name#12}. */
    public String issue() {
        return repo + "#" + issueNumber;
    }
}
