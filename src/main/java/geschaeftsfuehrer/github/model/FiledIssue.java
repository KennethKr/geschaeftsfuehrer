package geschaeftsfuehrer.github.model;

/** An issue that was filed earlier and how it stands: "open", "closed as completed", "closed as not planned". */
public record FiledIssue(String title, String standing) {}
