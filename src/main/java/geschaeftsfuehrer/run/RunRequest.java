package geschaeftsfuehrer.run;

import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.Issue;
import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.secrets.TokenSource;

/**
 * Everything needed to start a run. The start form builds one today; agents will build
 * the same thing, so nothing about starting a run lives in the UI.
 *
 * @param baseImage the image the repo's runs are built on, or null for the default
 * @param model     the model to run on, or null to leave it to the Claude CLI
 */
public record RunRequest(long projectId, long repoId, RepoRef repo, String baseImage, String model, Target target,
        String skillName, String skillDescription, String skillInstructions, String trigger, Starter starter,
        Access access) {

    /**
     * How the run reaches GitHub: as a person, with their token, or as an organisation's app.
     *
     * @param git         the token for cloning and pushing
     * @param actingAs    who that is, in words, for the record
     * @param authorName  the name the agent's commits carry
     * @param authorEmail the address the agent's commits carry
     * @param board       the project's board, where issues the run raises are put; null when it has none
     */
    public record Access(GitHubClient github, TokenSource git, String actingAs, String authorName,
            String authorEmail, BoardRef board) {}

    /**
     * Who started the run: an agent, with what it adds to its skill, or nobody in particular.
     *
     * @param extraInstructions the agent's own instructions on top of the skill's; empty when none
     * @param remembers         whether its runs on an issue continue one conversation
     * @param appEnvironment    whether the run gets a phone and a database of its own, when the repo has an app
     */
    public record Starter(Long agentId, String agentName, String extraInstructions, boolean remembers,
            boolean appEnvironment) {

        /** A run started by hand from the project page, with or without the app's environment. */
        public static Starter byHand(boolean appEnvironment) {
            return new Starter(null, null, "", false, appEnvironment);
        }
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
                    skillInstructions, model, trigger, starter.agentId(), starter.agentName(), access.actingAs());
            case Target.OnBranch onBranch -> new NewRun(projectId, repoId, null, null, null, onBranch.branch(),
                    skillName, skillDescription, skillInstructions, model, trigger, starter.agentId(),
                    starter.agentName(), access.actingAs());
        };
    }
}
