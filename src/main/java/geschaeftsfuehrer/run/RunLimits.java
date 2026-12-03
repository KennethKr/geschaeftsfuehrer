package geschaeftsfuehrer.run;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * How many runs may go at once. Every run draws on the same Claude usage, so the limit that
 * matters is the total, across every project. A project may have a lower cap of its own, so
 * that one busy project cannot take every slot. A person sets both in the app; until they do,
 * the overall cap is the default the app was started with and projects have none. They are
 * read each time they are needed, so a change counts at once.
 */
@Repository
public class RunLimits {

    /** More than this at once is a typing mistake, not a plan. */
    public static final int MOST = 20;

    /** Whether another run may start in a project now, and if not, which cap is in the way. */
    public enum Room { FREE, ALL_BUSY, PROJECT_BUSY }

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

    /** The project's own cap, if it has one. */
    public Optional<Integer> inProject(long projectId) {
        return jdbc.sql("select runs_at_once from project where id = ? and runs_at_once is not null")
                .param(projectId).query(Integer.class).optional();
    }

    /** Sets the project's own cap; null takes it away again. */
    public void inProject(long projectId, Integer runs) {
        jdbc.sql("update project set runs_at_once = ? where id = ?").params(runs, projectId).update();
    }

    /** How many runs can go at once in a project: its own cap, and never more than the overall one. */
    public int desksIn(long projectId) {
        int overall = atOnce();
        return Math.min(overall, inProject(projectId).orElse(overall));
    }

    /** Whether another run may start in the project now. */
    public Room roomIn(long projectId) {
        if (running("") >= atOnce()) {
            return Room.ALL_BUSY;
        }
        Optional<Integer> own = inProject(projectId);
        return own.isPresent() && running(" and project_id = " + projectId) >= own.get() ? Room.PROJECT_BUSY : Room.FREE;
    }

    private int running(String where) {
        return jdbc.sql("select count(*) from run where status = 'running'" + where).query(Integer.class).single();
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
