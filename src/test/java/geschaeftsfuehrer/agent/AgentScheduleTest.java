package geschaeftsfuehrer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.scheduling.support.CronExpression;

class AgentScheduleTest {

    static final ZoneId OSLO = ZoneId.of("Europe/Oslo");
    /** A Wednesday. */
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 2, 10, 30, 0, 0, OSLO);
    static final CronExpression MONDAYS_AT_SIX = AgentSchedule.parse("0 6 * * 1").orElseThrow();

    @ParameterizedTest
    @ValueSource(strings = {"0 6 * * 1", "  0 6 * * 1  ", "*/15 * * * *", "0 6 * * MON-FRI", "30 2 1 * *", "@daily", "@weekly", "@hourly"})
    void acceptsFiveFieldCronAndShortcuts(String cron) {
        assertThat(AgentSchedule.parse(cron)).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "every monday", "0 6 * *", "0 0 6 * * 1", "61 6 * * 1", "0 6 * * 9", "@fortnightly", "0 6 * * 1; rm -rf /"})
    void rejectsWhatIsNotASchedule(String cron) {
        assertThat(AgentSchedule.parse(cron)).isEmpty();
    }

    @Test
    void aScheduleHasMinutePrecisionAndStartsOnTheMinute() {
        assertThat(AgentSchedule.next(AgentSchedule.parse("5 * * * *").orElseThrow(), NOW, 1))
                .containsExactly(ZonedDateTime.of(2026, 12, 2, 11, 5, 0, 0, OSLO));
    }

    @Test
    void listsTheNextMomentsInOrder() {
        assertThat(AgentSchedule.next(MONDAYS_AT_SIX, NOW, 3)).containsExactly(
                ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, OSLO),
                ZonedDateTime.of(2026, 12, 14, 6, 0, 0, 0, OSLO),
                ZonedDateTime.of(2026, 12, 21, 6, 0, 0, 0, OSLO));
        assertThat(AgentSchedule.next(MONDAYS_AT_SIX, NOW, 0)).isEmpty();
    }

    @Test
    void theLatestDueMomentIsTheLastOneThatHasComeRound() {
        ZonedDateTime threeWeeksOn = NOW.plusWeeks(3);

        assertThat(AgentSchedule.latestDue(MONDAYS_AT_SIX, NOW, threeWeeksOn))
                .contains(ZonedDateTime.of(2026, 12, 21, 6, 0, 0, 0, OSLO));
    }

    @Test
    void aMomentIsDueExactlyWhenItArrivesAndNotBefore() {
        ZonedDateTime monday = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, OSLO);

        assertThat(AgentSchedule.latestDue(MONDAYS_AT_SIX, NOW, monday.minusSeconds(1))).isEmpty();
        assertThat(AgentSchedule.latestDue(MONDAYS_AT_SIX, NOW, monday)).contains(monday);
        assertThat(AgentSchedule.latestDue(MONDAYS_AT_SIX, monday, monday.plusDays(6))).isEmpty();
    }

    @Test
    void sixInTheMorningStaysSixAcrossTheClockChange() {
        ZonedDateTime beforeSummerTime = ZonedDateTime.of(2027, 3, 27, 12, 0, 0, 0, OSLO);

        assertThat(AgentSchedule.next(MONDAYS_AT_SIX, beforeSummerTime, 1).get(0).getHour()).isEqualTo(6);
    }

    @Test
    void saysAMomentInPlainWords() {
        assertThat(AgentSchedule.inWords(ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, OSLO))).isEqualTo("Monday 7 December 06:00");
    }
}
