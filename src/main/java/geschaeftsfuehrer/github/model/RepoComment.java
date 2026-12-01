package geschaeftsfuehrer.github.model;

/** A comment somewhere in a repo, with the issue it is on. The body is text from whoever wrote it. */
public record RepoComment(long id, int issueNumber, String author, String authorAssociation, String body,
        String createdAt) {}
