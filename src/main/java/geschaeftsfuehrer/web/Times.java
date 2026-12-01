package geschaeftsfuehrer.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

import org.springframework.stereotype.Component;

/** Says when something happened the way a person would: how long ago, or the date once it is old. */
@Component("times")
public class Times {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);

    private final Clock clock;

    public Times(Clock clock) {
        this.clock = clock;
    }

    /** @param stored a moment as the database holds it (ISO-8601), or null */
    public String ago(String stored) {
        if (stored == null) {
            return "";
        }
        Instant then;
        try {
            then = Instant.parse(stored);
        } catch (DateTimeParseException e) {
            return stored;
        }
        Duration since = Duration.between(then, clock.instant());
        if (since.isNegative() || since.toHours() >= 24) {
            return DATE.format(then.atZone(clock.getZone()));
        }
        if (since.toMinutes() < 1) {
            return "just now";
        }
        return since.toMinutes() < 60 ? since.toMinutes() + " min ago" : since.toHours() + " h ago";
    }
}
