package geschaeftsfuehrer.github.model;

/**
 * A repo as GitHub describes it right now. {@code id} never changes; the rest can.
 * GitHub counts pull requests in {@code openIssues}. {@code organisation} says whether the owner
 * is an organisation and not a person.
 */
public record GitHubRepo(long id, String owner, String name, boolean isPrivate, int openIssues, String htmlUrl,
        String defaultBranch, boolean organisation) {

    public RepoRef ref() {
        return new RepoRef(owner, name);
    }
}
