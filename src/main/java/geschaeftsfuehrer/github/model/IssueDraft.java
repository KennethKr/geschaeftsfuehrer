package geschaeftsfuehrer.github.model;

import java.util.List;

/** An issue to open. */
public record IssueDraft(String title, String body, List<String> labels) {}
