package geschaeftsfuehrer.github;

import java.util.List;
import java.util.Optional;

import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.FiledIssue;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.github.model.Issue;
import geschaeftsfuehrer.github.model.IssueComment;
import geschaeftsfuehrer.github.model.IssueDraft;
import geschaeftsfuehrer.github.model.PullRequestDraft;
import geschaeftsfuehrer.github.model.Raised;
import geschaeftsfuehrer.github.model.RepoComment;
import geschaeftsfuehrer.github.model.RepoRef;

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
    /** Every file on a branch, as paths from the top of the repo. A very large repo's list may be cut short. */
    GitHubResult<List<String>> listFiles(RepoRef ref, String branch);

    GitHubResult<String> createComment(RepoRef ref, int number, String body);

    /** Puts a reaction such as {@code eyes} or {@code +1} on a comment. Answers the reaction's id. */
    GitHubResult<Long> reactToComment(RepoRef ref, long commentId, String content);

    /** Puts a reaction on the issue itself. Answers the reaction's id. */
    GitHubResult<Long> reactToIssue(RepoRef ref, int number, String content);

    /** Opens a pull request and answers with its URL. */
    GitHubResult<String> createPullRequest(RepoRef ref, PullRequestDraft draft);

    /** The URL of the open pull request from this branch of the repo, if there is one. */
    GitHubResult<Optional<String>> findOpenPullRequest(RepoRef ref, String branch);

    /** Opens an issue and answers with its URL. */
    GitHubResult<Raised> createIssue(RepoRef ref, IssueDraft draft);

    /** Puts an issue on a project board, by the name GitHub gave it when it was raised. Answers the card's id. */
    GitHubResult<String> addToBoard(BoardRef ref, Board board, String issueNodeId);

    /**
     * The columns of a Projects board: the options of its Status field, in board order.
     * Empty when the board has no Status field.
     */
    GitHubResult<List<String>> boardColumns(BoardRef board);

    /** The board with every issue on it and the column each is in. */
    GitHubResult<Board> board(BoardRef board);

    /** Moves an item to a column of its board and answers with the item's id. */
    GitHubResult<String> moveItem(BoardRef ref, Board board, String itemId, Board.Column column);

    /** Comments made anywhere in the repo's issues at or after {@code since} (an ISO instant), oldest first. */
    GitHubResult<List<RepoComment>> commentsSince(RepoRef ref, String since);

    /** The issues carrying this label, open and closed, newest first. At most a hundred. */
    GitHubResult<List<FiledIssue>> listFiled(RepoRef ref, String label);
}
