package shiftlead.run;

/** What is known when a run starts. The skill fields are copied, not referenced. */
public record NewRun(long projectId, long repoId, int issueNumber, String issueTitle, String issueUrl,
        String skillName, String skillDescription, String skillInstructions, String trigger) {}
