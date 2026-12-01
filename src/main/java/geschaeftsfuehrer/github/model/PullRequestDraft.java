package geschaeftsfuehrer.github.model;

/** A pull request to open: merge {@code head} into {@code base}. */
public record PullRequestDraft(String title, String head, String base, String body) {}
