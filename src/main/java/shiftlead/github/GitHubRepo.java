package shiftlead.github;

/**
 * A repo as GitHub describes it right now. {@code id} never changes; the rest can.
 * GitHub counts pull requests in {@code openIssues}.
 */
public record GitHubRepo(long id, String owner, String name, boolean isPrivate, int openIssues, String htmlUrl,
        String defaultBranch) {

    public RepoRef ref() {
        return new RepoRef(owner, name);
    }
}
