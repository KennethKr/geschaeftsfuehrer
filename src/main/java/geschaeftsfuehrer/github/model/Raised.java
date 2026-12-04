package geschaeftsfuehrer.github.model;

/**
 * An issue that was just raised.
 *
 * @param url    where a person finds it
 * @param nodeId GitHub's own name for it, which is what a project board is told to add; null when GitHub gave none
 */
public record Raised(String url, String nodeId) {}
