package geschaeftsfuehrer.agent;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.scheduling.support.CronExpression;

/** When a scheduled agent works: a standard five-field cron expression, or a shortcut such as @daily. */
public final class AgentSchedule {

    private static final DateTimeFormatter IN_WORDS = DateTimeFormatter.ofPattern("EEEE d MMMM HH:mm", Locale.ENGLISH);

    private AgentSchedule() {}

    public static Optional<CronExpression> parse(String cron) {
        String typed = cron.strip();
        // Spring's cron has a leading seconds field; a schedule here has minute precision.
        String withSeconds = typed.startsWith("@") ? typed : "0 " + typed;
        boolean fiveFields = typed.startsWith("@") || typed.split("\\s+").length == 5;
        return fiveFields && CronExpression.isValidExpression(withSeconds)
                ? Optional.of(CronExpression.parse(withSeconds))
                : Optional.empty();
    }

    /** The next moments the schedule comes round after {@code from}. */
    public static List<ZonedDateTime> next(CronExpression cron, ZonedDateTime from, int count) {
        List<ZonedDateTime> moments = new ArrayList<>();
        ZonedDateTime moment = cron.next(from);
        while (moment != null && moments.size() < count) {
            moments.add(moment);
            moment = cron.next(moment);
        }
        return moments;
    }

    /** The latest moment the schedule came round after {@code after} and no later than {@code now}. */
    static Optional<ZonedDateTime> latestDue(CronExpression cron, ZonedDateTime after, ZonedDateTime now) {
        ZonedDateTime latest = null;
        ZonedDateTime moment = cron.next(after);
        while (moment != null && !moment.isAfter(now)) {
            latest = moment;
            moment = cron.next(moment);
        }
        return Optional.ofNullable(latest);
    }

    public static String inWords(ZonedDateTime moment) {
        return IN_WORDS.format(moment);
    }
}
