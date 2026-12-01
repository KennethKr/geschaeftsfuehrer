package geschaeftsfuehrer.github.model;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** An issue as a person points at it: a GitHub URL, {@code owner/name#12}, or just a number. */
public record IssueRef(Optional<RepoRef> repo, int number) {

    private static final Pattern URL = Pattern.compile(
            "(?:https?://)?github\\.com/([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)/issues/([1-9][0-9]{0,8})(?:[/?#].*)?");
    private static final Pattern SHORT = Pattern.compile("([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)#([1-9][0-9]{0,8})");
    private static final Pattern NUMBER = Pattern.compile("#?([1-9][0-9]{0,8})");

    public static Optional<IssueRef> parse(String input) {
        String typed = input.strip();
        for (Pattern pattern : new Pattern[] {URL, SHORT}) {
            Matcher matcher = pattern.matcher(typed);
            if (matcher.matches()) {
                return Optional.of(new IssueRef(Optional.of(new RepoRef(matcher.group(1), matcher.group(2))),
                        Integer.parseInt(matcher.group(3))));
            }
        }
        Matcher number = NUMBER.matcher(typed);
        return number.matches()
                ? Optional.of(new IssueRef(Optional.empty(), Integer.parseInt(number.group(1))))
                : Optional.empty();
    }
}
