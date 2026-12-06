package geschaeftsfuehrer.agent;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AgentStore {

    /** An agent that has failed this many times in a row switches itself off. */
    static final int MAX_FAILURES = 3;

    private static final String SELECT = "select agent.*, skill.name as skill_name,"
            + " repo.owner || '/' || repo.name as repo_name"
            + " from agent join skill on skill.id = agent.skill_id left join repo on repo.id = agent.repo_id";

    private final JdbcClient jdbc;

    AgentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Agent> agentsOf(long projectId) {
        return jdbc.sql(SELECT + " where agent.project_id = ? order by agent.name collate nocase")
                .param(projectId).query(AgentStore::agent).list();
    }

    public Optional<Agent> agent(long id) {
        return jdbc.sql(SELECT + " where agent.id = ?").param(id).query(AgentStore::agent).optional();
    }

    public Optional<Agent> named(long projectId, String name) {
        return jdbc.sql(SELECT + " where agent.project_id = ? and agent.name = ?")
                .params(projectId, name).query(AgentStore::agent).optional();
    }

    /** Agents that are switched on and run on a schedule, in every project. */
    List<Agent> scheduled() {
        return jdbc.sql(SELECT + " where agent.enabled = 1 and agent.kind = 'schedule' order by agent.id")
                .query(AgentStore::agent).list();
    }

    /** The switched-on agent a column of the project's board belongs to, to pick up from or to work in, if there is one. */
    public Optional<Agent> onColumn(long projectId, String column) {
        return jdbc.sql(SELECT + " where agent.project_id = ? and agent.kind = 'state'"
                        + " and (agent.board_column = ? or agent.working_column = ?) and agent.enabled = 1"
                        + " order by agent.board_column = ? desc limit 1")
                .params(projectId, column, column, column).query(AgentStore::agent).optional();
    }

    /** Agents that switched themselves off after failing, in every project. */
    public List<Agent> gaveUp() {
        return jdbc.sql(SELECT + " where agent.enabled = 0 and agent.disabled_reason is not null order by agent.name")
                .query(AgentStore::agent).list();
    }

    /** The names of the agents that use a skill. */
    public List<String> usingSkill(long skillId) {
        return jdbc.sql("select name from agent where skill_id = ? order by name collate nocase")
                .param(skillId).query(String.class).list();
    }

    /** False when the project already has an agent with that name. Scheduled moments before {@code now} are not owed. */
    public boolean create(long projectId, AgentForm form, Instant now) {
        return save("insert or ignore into agent (name, skill_id, instructions, model, kind, repo_id, branch, cron,"
                + " board_column, working_column, eager, remembers, app_environment, last_due_at, project_id)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", form, now, projectId);
    }

    /** False when another agent in the project has that name. A changed schedule starts counting from {@code now}. */
    public boolean update(long id, AgentForm form, Instant now) {
        return save("update or ignore agent set name = ?, skill_id = ?, instructions = ?, model = ?, kind = ?,"
                + " repo_id = ?, branch = ?, cron = ?, board_column = ?, working_column = ?, eager = ?,"
                + " remembers = ?, app_environment = ?, last_due_at = ? where id = ?", form, now, id);
    }

    /** Writes the form's fields in the one order both statements use, keeping only its own kind's fields. */
    private boolean save(String sql, AgentForm form, Instant now, long key) {
        boolean scheduled = form.scheduled();
        boolean onColumn = !scheduled;
        return jdbc.sql(sql)
                .params(form.name(), form.skillId(), form.instructions(), orNull(form.model()), form.kind(),
                        only(scheduled, form.repoId()), only(scheduled, orNull(form.branch())),
                        only(scheduled, form.cron()), only(onColumn, form.boardColumn()),
                        only(onColumn, orNull(form.workingColumn())),
                        flag(onColumn, form.eager()), flag(onColumn, form.remembers()), form.appEnvironment() ? 1 : 0,
                        now.toString(), key)
                .update() == 1;
    }

    /** A field that only one kind of agent has: its value for that kind, nothing for the other. */
    private static <T> T only(boolean applies, T value) {
        return applies ? value : null;
    }

    private static int flag(boolean applies, boolean set) {
        return applies && set ? 1 : 0;
    }

    public void delete(long id) {
        jdbc.sql("delete from agent where id = ?").param(id).update();
    }

    /** Switching an agent on forgives its failures; scheduled moments missed while it was off are not owed. */
    public void enable(long id, boolean enabled, Instant now) {
        jdbc.sql("update agent set enabled = ?, failures = 0, disabled_reason = null, last_due_at = ? where id = ?")
                .params(enabled ? 1 : 0, now.toString(), id).update();
    }

    void dealtWith(long id, Instant due) {
        jdbc.sql("update agent set last_due_at = ? where id = ?").params(due.toString(), id).update();
    }

    void succeeded(long id) {
        jdbc.sql("update agent set failures = 0 where id = ?").param(id).update();
    }

    /** Counts a failure, and switches the agent off when it has failed too often in a row. */
    void failed(long id, String why) {
        jdbc.sql("update agent set failures = failures + 1,"
                        + " enabled = case when failures + 1 >= ? then 0 else enabled end,"
                        + " disabled_reason = case when failures + 1 >= ? then ? else disabled_reason end"
                        + " where id = ?")
                .params(MAX_FAILURES, MAX_FAILURES,
                        "Switched off after " + MAX_FAILURES + " failures in a row. The last one: " + why, id)
                .update();
    }

    private static String orNull(String text) {
        return text.isEmpty() ? null : text;
    }

    private static Agent agent(ResultSet row, int rowNumber) throws SQLException {
        long repoId = row.getLong("repo_id");
        Long repo = row.wasNull() ? null : repoId;
        return new Agent(row.getLong("id"), row.getLong("project_id"), row.getString("name"),
                row.getLong("skill_id"), row.getString("skill_name"), row.getString("instructions"),
                row.getString("model"), row.getString("kind"), repo,
                row.getString("repo_name"), row.getString("branch"), row.getString("cron"),
                row.getString("board_column"), row.getBoolean("enabled"), row.getInt("failures"),
                row.getString("disabled_reason"), row.getString("last_due_at"), row.getBoolean("eager"), row.getBoolean("remembers"), row.getString("working_column"),
                row.getBoolean("app_environment"));
    }
}
