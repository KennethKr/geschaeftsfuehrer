package geschaeftsfuehrer.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class TimesTest {

    private final Times times = new Times(Clock.fixed(Instant.parse("2026-11-30T14:00:00Z"), ZoneId.of("Europe/Oslo")));

    @Test
    void aMomentAgoIsJustNow() {
        assertThat(times.ago("2026-11-30T13:59:01Z")).isEqualTo("just now");
    }

    @Test
    void withinTheHourCountsMinutes() {
        assertThat(times.ago("2026-11-30T13:59:00Z")).isEqualTo("1 min ago");
        assertThat(times.ago("2026-11-30T13:00:01Z")).isEqualTo("59 min ago");
    }

    @Test
    void withinTheDayCountsHours() {
        assertThat(times.ago("2026-11-30T13:00:00Z")).isEqualTo("1 h ago");
        assertThat(times.ago("2026-11-29T14:00:01Z")).isEqualTo("23 h ago");
    }

    @Test
    void olderIsADateInTheLocalZone() {
        assertThat(times.ago("2026-11-29T14:00:00Z")).isEqualTo("29 Nov 15:00");
    }

    @Test
    void theFutureIsADateToo() {
        assertThat(times.ago("2026-11-30T14:00:01Z")).isEqualTo("30 Nov 15:00");
    }

    @Test
    void nothingStaysNothingAndNonsenseStaysAsTyped() {
        assertThat(times.ago(null)).isEmpty();
        assertThat(times.ago("soon")).isEqualTo("soon");
    }
}
