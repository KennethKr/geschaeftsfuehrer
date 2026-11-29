package shiftlead.github;

/** Every way asking GitHub about a repo can end. */
public sealed interface RepoLookup {

    record Found(GitHubRepo repo) implements RepoLookup {}

    /** No token is configured, so GitHub was not called. */
    record NoToken() implements RepoLookup {}

    /** GitHub rejected the token. */
    record Unauthorised() implements RepoLookup {}

    /** The repo does not exist or the token cannot see it; GitHub does not say which. */
    record NotFound() implements RepoLookup {}

    record RateLimited() implements RepoLookup {}

    /** No usable answer: network failure, server error, or a body that is not GitHub's. */
    record Unreachable() implements RepoLookup {}
}
