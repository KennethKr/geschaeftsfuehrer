package geschaeftsfuehrer;

import geschaeftsfuehrer.github.GitHubRepo;
import geschaeftsfuehrer.github.GitHubResult;

/** What a repo row shows about the repo right now. */
record RepoStatus(boolean ok, String text) {

    static RepoStatus of(GitHubResult<GitHubRepo> lookup) {
        return switch (lookup) {
            case GitHubResult.Ok<GitHubRepo> found ->
                    new RepoStatus(true, found.value().openIssues() + " open issues and pull requests");
            case GitHubResult.Failed<GitHubRepo> failed ->
                    new RepoStatus(false, failed.failure().message());
        };
    }
}
