package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;

/** What a person can change about the whole of Geschäftsführer, over real HTTP. */
class SettingsTest extends AppTestBase {

    @Test
    void thePageShowsHowManyRunsMayGoAtOnceAndStartsFromTheDefault() {
        HttpResponse<String> page = get("/settings");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Runs at once").contains("name=\"runs\"").contains("value=\"2\"");
        assertThat(get("/").body()).contains("href=\"/settings\"");
    }

    @Test
    void theNumberOfRunsAtOnceCanBeChangedAndIsKept() {
        HttpResponse<String> saved = post("/settings/runs-at-once", "runs", " 5 ");

        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(saved.uri().getPath()).isEqualTo("/settings");
        assertThat(saved.body()).contains("value=\"5\"");
        assertThat(jdbc.sql("select value from setting where name = 'runs-at-once'").query(String.class).single())
                .isEqualTo("5");

        post("/settings/runs-at-once", "runs", "1");
        assertThat(get("/settings").body()).contains("value=\"1\"");
        assertThat(count("setting")).isEqualTo(1);
    }

    @Test
    void aNumberThatIsNoneOrTooManyOrNotANumberIsRefusedAndNothingChanges() {
        post("/settings/runs-at-once", "runs", "3");

        for (String bad : new String[] {"0", "-1", "21", "many", "", "2.5", "1e1"}) {
            HttpResponse<String> refused = post("/settings/runs-at-once", "runs", bad);

            assertThat(refused.statusCode()).as(bad).isEqualTo(422);
            assertThat(refused.body()).as(bad).contains("Enter a whole number from 1 to 20.").contains("value=\"3\"");
        }
        assertThat(jdbc.sql("select value from setting").query(String.class).single()).isEqualTo("3");
    }

    @Test
    void theLargestNumberAllowedIsAccepted() {
        assertThat(post("/settings/runs-at-once", "runs", "20").body()).contains("value=\"20\"");
    }
}
