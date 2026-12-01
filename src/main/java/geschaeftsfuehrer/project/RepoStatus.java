package geschaeftsfuehrer.project;

import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.GitHubRepo;

/** What a repo row shows about the repo right now. */
public record RepoStatus(boolean ok, String text) {

    public static RepoStatus of(GitHubResult<GitHubRepo> lookup) {
        return switch (lookup) {
            case GitHubResult.Ok<GitHubRepo> found ->
                    new RepoStatus(true, found.value().openIssues() + " open issues and pull requests");
            case GitHubResult.Failed<GitHubRepo> failed ->
                    new RepoStatus(false, failed.failure().message());
        };
    }
}
