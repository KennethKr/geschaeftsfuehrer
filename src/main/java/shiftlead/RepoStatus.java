package shiftlead;

import shiftlead.github.Keychain;
import shiftlead.github.RepoLookup;

/** What a person is told about a repo lookup. The one place lookups are put into words. */
record RepoStatus(boolean ok, String text) {

    static RepoStatus of(RepoLookup lookup) {
        return switch (lookup) {
            case RepoLookup.Found found ->
                    new RepoStatus(true, found.repo().openIssues() + " open issues and pull requests");
            case RepoLookup.NoToken noToken ->
                    new RepoStatus(false, "No GitHub token. Store one with: " + Keychain.STORE_GITHUB_TOKEN);
            case RepoLookup.Unauthorised unauthorised ->
                    new RepoStatus(false, "GitHub rejected the token.");
            case RepoLookup.NotFound notFound ->
                    new RepoStatus(false, "Repo not found, or the token has no access to it.");
            case RepoLookup.RateLimited rateLimited ->
                    new RepoStatus(false, "GitHub rate limit reached. Try again later.");
            case RepoLookup.Unreachable unreachable ->
                    new RepoStatus(false, "Could not reach GitHub.");
        };
    }
}
