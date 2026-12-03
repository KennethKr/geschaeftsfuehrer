package geschaeftsfuehrer.run;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * How many runs may go at once, across every project. Every run draws on the same Claude usage,
 * so the limit that matters is the total. A person sets it in the app; until they do, it is the
 * default the app was started with. It is read each time it is needed, so a change counts at once.
 */
@Repository
public class RunLimits {

    /** More than this at once is a typing mistake, not a plan. */
    public static final int MOST = 20;

    private static final String NAME = "runs-at-once";

    private final JdbcClient jdbc;
    private final int byDefault;

    RunLimits(JdbcClient jdbc, @Value("${geschaeftsfuehrer.agents.max-running}") int byDefault) {
        this.jdbc = jdbc;
        this.byDefault = byDefault;
    }

    public int atOnce() {
        return jdbc.sql("select value from setting where name = ?").param(NAME).query(String.class).optional()
                .flatMap(RunLimits::allowed).orElse(byDefault);
    }

    public void atOnce(int runs) {
        jdbc.sql("insert into setting (name, value) values (?, ?) on conflict (name) do update set value = excluded.value")
                .params(NAME, Integer.toString(runs)).update();
    }

    /** What a person typed, as a number of runs, if it is a whole number from 1 to {@link #MOST}. */
    public static Optional<Integer> allowed(String typed) {
        String digits = typed.strip();
        if (!digits.matches("\\d{1,2}")) {
            return Optional.empty();
        }
        int runs = Integer.parseInt(digits);
        return runs >= 1 && runs <= MOST ? Optional.of(runs) : Optional.empty();
    }
}
