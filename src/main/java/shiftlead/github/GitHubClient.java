package shiftlead.github;

/**
 * The only way the app talks to GitHub, so the personal-token implementation
 * can be swapped for a GitHub App without touching callers.
 */
public interface GitHubClient {

    RepoLookup getRepo(RepoRef ref);
}
