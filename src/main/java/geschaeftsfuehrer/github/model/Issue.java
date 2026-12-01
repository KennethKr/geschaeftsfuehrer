package geschaeftsfuehrer.github.model;

/** An issue as GitHub describes it right now. Title and body are text from whoever wrote them. */
public record Issue(int number, String title, String body, String author, String authorAssociation, String htmlUrl,
        boolean isPullRequest) {}
