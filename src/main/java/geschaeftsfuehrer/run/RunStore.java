package geschaeftsfuehrer.run;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RunStore {

    private static final String SELECT = "select run.*, repo.owner || '/' || repo.name as repo_name"
            + " from run join repo on repo.id = run.repo_id";

    private final JdbcClient jdbc;

    RunStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records a new running run. An issue has at most one active run, so starting a second one
     * answers the first instead. Jobs have no such limit.
     */
    public Run startOrJoin(NewRun run) {
        Long inserted = jdbc.sql("insert or ignore into run (project_id, repo_id, issue_number, issue_title,"
                        + " issue_url, target_branch, skill_name, skill_description, skill_instructions, model,"
                        + " trigger, agent_id, agent_name, acted_as, status)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'running') returning id")
                .params(run.projectId(), run.repoId(), run.issueNumber(), run.issueTitle(), run.issueUrl(),
                        run.targetBranch(), run.skillName(), run.skillDescription(), run.skillInstructions(),
                        run.model(), run.trigger(), run.agentId(), run.agentName(), run.actedAs())
                .query(Long.class).optional().orElse(null);
        if (inserted != null) {
            return run(inserted).orElseThrow();
        }
        return jdbc.sql(SELECT + " where run.repo_id = ? and run.issue_number = ? and run.status = 'running'")
                .params(run.repoId(), run.issueNumber())
                .query(RunStore::run)
                .single();
    }

    /** A filed issue, as the run page lists it. */
    public record Filed(String title, String url) {}

    void filed(long id, String title, String url) {
        change("insert or ignore into run_filed_issue (run_id, url, title) values (?, ?, ?)", id, url, title);
    }

    /** The issues a run raised, in the order GitHub numbered them. */
    public List<Filed> filedBy(long id) {
        return jdbc.sql("select title, url from run_filed_issue where run_id = ? order by length(url), url")
                .param(id).query(Filed.class).list();
    }

    public Optional<Run> run(long id) {
        return jdbc.sql(SELECT + " where run.id = ?").param(id).query(RunStore::run).optional();
    }

    /** Newest first. */
    public List<Run> runsOf(long projectId) {
        return jdbc.sql(SELECT + " where run.project_id = ? order by run.id desc limit 50")
                .param(projectId).query(RunStore::run).list();
    }

    /** Whether the issue has a run in progress. */
    public boolean activeOn(long repoId, int issueNumber) {
        return jdbc.sql("select count(*) from run where repo_id = ? and issue_number = ? and status = 'running'")
                .params(repoId, issueNumber).query(Integer.class).single() > 0;
    }

    /** Whether the agent has a run in progress. */
    public boolean runningFor(long agentId) {
        return jdbc.sql("select count(*) from run where agent_id = ? and status = 'running'")
                .param(agentId).query(Integer.class).single() > 0;
    }

    /** The agent's most recent run, if it has run. */
    public Optional<Run> lastOf(long agentId) {
        return jdbc.sql(SELECT + " where run.agent_id = ? order by run.id desc limit 1")
                .param(agentId).query(RunStore::run).optional();
    }

    /** Every run in progress, in every project, the longest-running first. */
    public List<Run> active() {
        return jdbc.sql(SELECT + " where run.status = 'running' order by run.id").query(RunStore::run).list();
    }

    /** The latest runs that have ended, in every project, newest first. */
    public List<Run> ended(int limit) {
        return jdbc.sql(SELECT + " where run.status <> 'running' order by run.id desc limit ?")
                .param(limit).query(RunStore::run).list();
    }

    /** How many runs have started at or after a moment, given as an ISO instant. */
    public int startedSince(String instant) {
        return jdbc.sql("select count(*) from run where started_at >= ?").param(instant).query(Integer.class).single();
    }

    public List<Long> running() {
        return jdbc.sql("select id from run where status = 'running' order by id").query(Long.class).list();
    }

    void branch(long id, String branch) {
        change("update run set branch = ? where id = ?", branch, id);
    }

    /** Says whether the run started a conversation or continued one. */
    void memory(long id, String inWords) {
        change("update run set memory = ? where id = ?", inWords, id);
    }

    void delivered(long id, String commentUrl, String pullRequestUrl) {
        change("update run set comment_url = ?, pull_request_url = ? where id = ?", commentUrl, pullRequestUrl, id);
    }

    /** Ends a run. A run that has already ended keeps its first ending. */
    void finish(long id, RunStatus status, String detail, String result) {
        finish(id, status, detail, result, false);
    }

    /** Ends a run, saying whether it failed because its environment would not start. */
    void finish(long id, RunStatus status, String detail, String result, boolean environmentFailed) {
        change("update run set status = ?, detail = ?, result = ?, environment_failed = ?,"
                + " finished_at = strftime('%Y-%m-%dT%H:%M:%SZ', 'now')"
                + " where id = ? and status = 'running'", status.stored(), detail, result, environmentFailed ? 1 : 0, id);
    }

    private void change(String sql, Object... values) {
        jdbc.sql(sql).params(values).update();
    }

    private static Run run(ResultSet row, int rowNumber) throws SQLException {
        return new Run(row.getLong("id"), row.getLong("project_id"), row.getLong("repo_id"),
                row.getString("repo_name"), (Integer) row.getObject("issue_number"), row.getString("issue_title"),
                row.getString("issue_url"), row.getString("target_branch"), row.getString("skill_name"), row.getString("skill_description"),
                row.getString("skill_instructions"), row.getString("model"), row.getString("trigger"),
                RunStatus.ofStored(row.getString("status")), row.getString("detail"), row.getString("result"),
                row.getString("comment_url"), row.getString("pull_request_url"), row.getString("branch"),
                row.getString("started_at"), row.getString("finished_at"), (Long) longOrNull(row, "agent_id"),
                row.getString("agent_name"), row.getString("acted_as"), row.getString("memory"),
                row.getBoolean("environment_failed"));
    }

    private static Long longOrNull(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }
}
