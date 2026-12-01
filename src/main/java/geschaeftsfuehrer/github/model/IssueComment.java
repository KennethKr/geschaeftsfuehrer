package geschaeftsfuehrer.github.model;

/**
 * One comment on an issue. The body is text from whoever wrote it.
 *
 * @param id GitHub's number for the comment, or 0 when it gave none
 */
public record IssueComment(long id, String author, String authorAssociation, String body, String createdAt) {

    private static final java.util.Set<String> TRUSTED = java.util.Set.of("OWNER", "MEMBER", "COLLABORATOR");

    /** Whether GitHub says the author may push to the repo. Anyone else's text is untrusted input. */
    public static boolean trusted(String authorAssociation) {
        return TRUSTED.contains(authorAssociation);
    }
}
