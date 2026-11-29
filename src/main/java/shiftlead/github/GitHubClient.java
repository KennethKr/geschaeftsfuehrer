package shiftlead.github;

import java.util.List;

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
}
