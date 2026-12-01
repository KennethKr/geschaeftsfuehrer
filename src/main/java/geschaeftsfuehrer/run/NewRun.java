package geschaeftsfuehrer.run;

/**
 * What is known when a run starts. The skill fields are copied, not referenced. Either the
 * issue fields are set (a run on an issue) or {@code targetBranch} is (a job), never both.
 */
public record NewRun(long projectId, long repoId, Integer issueNumber, String issueTitle, String issueUrl,
        String targetBranch, String skillName, String skillDescription, String skillInstructions, String model,
        String trigger, Long agentId, String agentName, String actedAs) {}
