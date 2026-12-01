package geschaeftsfuehrer.github.model;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The address of a repo on GitHub. It can change when a repo is renamed, so it is never an identity. */
public record RepoRef(String owner, String name) {

    private static final Pattern INPUT = Pattern.compile(
            "(?:(?:https?://)?github\\.com/)?([A-Za-z0-9-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?(?:/[^?#\\s]*)?");

    /** Accepts {@code owner/name} or a GitHub URL, as a person would paste it. */
    public static Optional<RepoRef> parse(String input) {
        Matcher matcher = INPUT.matcher(input.trim());
        if (!matcher.matches() || matcher.group(2).matches("\\.+")) {
            return Optional.empty();
        }
        return Optional.of(new RepoRef(matcher.group(1), matcher.group(2)));
    }
}
