package shiftlead.github;

import java.util.List;
import java.util.Optional;

/**
 * The only way the app talks to GitHub's API, so the personal-token implementation
 * can be swapped for a GitHub App without touching callers.
 */
public interface GitHubClient {

    GitHubResult<GitHubRepo> getRepo(RepoRef ref);

    GitHubResult<Issue> getIssue(RepoRef ref, int number);

    /** All comments on an issue, oldest first. */
    GitHubResult<List<IssueComment>> listComments(RepoRef ref, int number);

    /** Posts a comment and answers with its URL. */
    GitHubResult<String> createComment(RepoRef ref, int number, String body);

    /** Opens a pull request and answers with its URL. */
    GitHubResult<String> createPullRequest(RepoRef ref, PullRequestDraft draft);

    /** The URL of the open pull request from this branch of the repo, if there is one. */
    GitHubResult<Optional<String>> findOpenPullRequest(RepoRef ref, String branch);

    /** Opens an issue and answers with its URL. */
    GitHubResult<String> createIssue(RepoRef ref, IssueDraft draft);

    /**
     * The columns of a Projects board: the options of its Status field, in board order.
     * Empty when the board has no Status field.
     */
    GitHubResult<List<String>> boardColumns(BoardRef board);

    /** The issues carrying this label, open and closed, newest first. At most a hundred. */
    GitHubResult<List<FiledIssue>> listFiled(RepoRef ref, String label);
}
