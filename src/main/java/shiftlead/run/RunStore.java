package shiftlead.run;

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

    /** Records a new running run, unless the issue already has one. Either way, answers the active run. */
    public Run startOrJoin(NewRun run) {
        jdbc.sql("insert or ignore into run (project_id, repo_id, issue_number, issue_title, issue_url, skill_name,"
                        + " skill_description, skill_instructions, trigger, status)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'running')")
                .params(run.projectId(), run.repoId(), run.issueNumber(), run.issueTitle(), run.issueUrl(),
                        run.skillName(), run.skillDescription(), run.skillInstructions(), run.trigger())
                .update();
        return jdbc.sql(SELECT + " where run.repo_id = ? and run.issue_number = ? and run.status = 'running'")
                .params(run.repoId(), run.issueNumber())
                .query(RunStore::run)
                .single();
    }

    public Optional<Run> run(long id) {
        return jdbc.sql(SELECT + " where run.id = ?").param(id).query(RunStore::run).optional();
    }

    /** Newest first. */
    public List<Run> runsOf(long projectId) {
        return jdbc.sql(SELECT + " where run.project_id = ? order by run.id desc limit 50")
                .param(projectId).query(RunStore::run).list();
    }

    public List<Long> running() {
        return jdbc.sql("select id from run where status = 'running' order by id").query(Long.class).list();
    }

    void branch(long id, String branch) {
        jdbc.sql("update run set branch = ? where id = ?").params(branch, id).update();
    }

    void delivered(long id, String commentUrl, String pullRequestUrl) {
        jdbc.sql("update run set comment_url = ?, pull_request_url = ? where id = ?")
                .params(commentUrl, pullRequestUrl, id).update();
    }

    /** Ends a run. A run that has already ended keeps its first ending. */
    void finish(long id, RunStatus status, String detail, String result) {
        jdbc.sql("update run set status = ?, detail = ?, result = ?,"
                        + " finished_at = strftime('%Y-%m-%dT%H:%M:%SZ', 'now')"
                        + " where id = ? and status = 'running'")
                .params(status.stored(), detail, result, id).update();
    }

    private static Run run(ResultSet row, int rowNumber) throws SQLException {
        return new Run(row.getLong("id"), row.getLong("project_id"), row.getLong("repo_id"),
                row.getString("repo_name"), row.getInt("issue_number"), row.getString("issue_title"),
                row.getString("issue_url"), row.getString("skill_name"), row.getString("skill_description"),
                row.getString("skill_instructions"), row.getString("trigger"),
                RunStatus.ofStored(row.getString("status")), row.getString("detail"), row.getString("result"),
                row.getString("comment_url"), row.getString("pull_request_url"), row.getString("branch"),
                row.getString("started_at"), row.getString("finished_at"));
    }
}
