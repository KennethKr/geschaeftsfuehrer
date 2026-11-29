package shiftlead.run;

import shiftlead.github.Issue;
import shiftlead.github.RepoRef;

/**
 * Everything needed to start a run. The start form builds one today; triggers will build
 * the same thing, so nothing about starting a run lives in the UI.
 */
public record RunRequest(long projectId, long repoId, RepoRef repo, String image, Issue issue, String skillName,
        String skillDescription, String skillInstructions, String trigger) {

    NewRun record() {
        return new NewRun(projectId, repoId, issue.number(), issue.title(), issue.htmlUrl(), skillName,
                skillDescription, skillInstructions, trigger);
    }
}
