package geschaeftsfuehrer.github.model;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A GitHub Projects board, as its URL names it: owned by an organisation or a user, with a number. */
public record BoardRef(boolean organisation, String owner, int number) {

    private static final Pattern URL = Pattern.compile(
            "(?:https?://)?github\\.com/(orgs|users)/([A-Za-z0-9-]+)/projects/([1-9][0-9]{0,8})(?:[/?#].*)?");

    public static Optional<BoardRef> parse(String input) {
        Matcher matcher = URL.matcher(input.strip());
        return matcher.matches()
                ? Optional.of(new BoardRef(matcher.group(1).equals("orgs"), matcher.group(2),
                        Integer.parseInt(matcher.group(3))))
                : Optional.empty();
    }

    /** The board's address, the same whatever was pasted. */
    public String url() {
        return "https://github.com/" + (organisation ? "orgs" : "users") + "/" + owner + "/projects/" + number;
    }
}
