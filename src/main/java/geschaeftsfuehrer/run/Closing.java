package geschaeftsfuehrer.run;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An agent's closing message on an issue, taken apart: what to post as a comment, and the
 * reaction it asked for instead of, or as well as, words. The agent asks with a line
 * {@code React: +1} as its first or second line, so a {@code Status:} line can come before it.
 *
 * @param comment  what is left to post; empty when the agent said nothing beyond a status
 * @param reaction one of GitHub's reactions, when the agent asked for one
 */
public record Closing(Optional<String> comment, Optional<String> reaction) {

    /** Every reaction GitHub has, by the name its API uses. */
    static final List<String> REACTIONS = List.of("+1", "-1", "laugh", "confused", "heart", "hooray", "rocket", "eyes");

    private static final Pattern REACT = Pattern.compile("(?i)react:\\s*(\\S+)\\s*");
    private static final Pattern STATUS = Pattern.compile("(?i)status:.*");
    private static final Set<String> KNOWN = Set.copyOf(REACTIONS);

    static Closing of(String message) {
        List<String> lines = new ArrayList<>(message.strip().lines().toList());
        for (int line = 0; line < Math.min(2, lines.size()); line++) {
            Matcher asked = REACT.matcher(lines.get(line));
            if (asked.matches() && KNOWN.contains(asked.group(1).toLowerCase())) {
                lines.remove(line);
                String rest = String.join("\n", lines).strip();
                boolean onlyStatus = lines.stream().allMatch(left -> left.isBlank() || STATUS.matcher(left).matches());
                return new Closing(onlyStatus ? Optional.empty() : Optional.of(rest),
                        Optional.of(asked.group(1).toLowerCase()));
            }
        }
        return new Closing(Optional.of(message), Optional.empty());
    }
}
