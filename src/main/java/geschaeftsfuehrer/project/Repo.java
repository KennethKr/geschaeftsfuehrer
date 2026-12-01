package geschaeftsfuehrer.project;

import geschaeftsfuehrer.github.model.RepoRef;

/**
 * A GitHub repo as we last saw it. {@code githubId} is its identity; owner and name are for display.
 *
 * @param baseImage      the image its runs are built on, or null for the default
 * @param suggestedImage the base image its files point to, or null when the default suits or nobody has looked
 * @param suggestedBy    the file that gave the suggestion away
 */
public record Repo(long id, long githubId, String owner, String name, boolean isPrivate, String baseImage,
        String suggestedImage, String suggestedBy) {

    /** Whether there is a suggestion that has not been taken. */
    public boolean hasUntakenSuggestion() {
        return suggestedImage != null && !suggestedImage.equals(baseImage);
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
