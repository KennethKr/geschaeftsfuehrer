package geschaeftsfuehrer.project;

import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.run.DockerSandbox;

/**
 * A GitHub repo as we last saw it. {@code githubId} is its identity; owner and name are for display.
 * {@code image} is the container image its runs use, or null for the default.
 */
public record Repo(long id, long githubId, String owner, String name, boolean isPrivate, String image) {

    /** The container image runs on this repo use. */
    public String imageOrDefault() {
        return image == null ? DockerSandbox.DEFAULT_IMAGE : image;
    }


    public RepoRef ref() {
        return new RepoRef(owner, name);
    }

    public String fullName() {
        return owner + "/" + name;
    }

    public String url() {
        return "https://github.com/" + fullName();
    }
}
