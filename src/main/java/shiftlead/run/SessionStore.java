package shiftlead.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The conversations remembering agents have going: one per agent and issue. A conversation's
 * files hold everything the agent read, so they stay under the data directory and are deleted
 * with it. Forgetting only drops the row; {@link #sweep} clears the files once nothing is running.
 */
@Repository
public class SessionStore {

    private static final Logger LOG = LoggerFactory.getLogger(SessionStore.class);

    /**
     * @param sessionId the CLI's name for the session, or null when no run has said it yet
     * @param readTo    when the newest comment the agent has been shown was written, or null
     * @param issueText a fingerprint of the issue as the agent last read it
     * @param lastRunId the run that last took part in it
     */
    public record Session(long id, String sessionId, String readTo, String issueText, Long lastRunId) {}

    private final JdbcClient jdbc;
    private final Path home;
    private final Duration maxAge;

    SessionStore(JdbcClient jdbc, @Value("${shiftlead.data-dir}") Path dataDir,
            @Value("${shiftlead.agents.session-max-age}") Duration maxAge) {
        this.jdbc = jdbc;
        this.home = dataDir.toAbsolutePath().resolve("sessions");
        this.maxAge = maxAge;
    }

    /** The agent's conversation on the issue, started now if there is none. */
    Session open(long repoId, int issueNumber, long agentId) {
        jdbc.sql("insert or ignore into session (repo_id, issue_number, agent_id, used_at) values (?, ?, ?, ?)")
                .params(repoId, issueNumber, agentId, Instant.now().toString()).update();
        return jdbc.sql("select id, session_id, read_to, issue_text, last_run_id from session"
                        + " where repo_id = ? and issue_number = ? and agent_id = ?")
                .params(repoId, issueNumber, agentId).query(Session.class).single();
    }

    /** Where a conversation's files are kept. The agent writes there as another user, so anyone may. */
    Path directory(long id) throws IOException {
        Path directory = Files.createDirectories(home.resolve(Long.toString(id)));
        directory.toFile().setWritable(true, false);
        return directory;
    }

    /** Records how far a conversation has got, after a run that took part in it. */
    void keep(long id, String sessionId, String readTo, String issueText, long runId) {
        jdbc.sql("update session set session_id = ?, read_to = ?, issue_text = ?, last_run_id = ?, used_at = ? where id = ?")
                .params(sessionId, readTo, issueText, runId, Instant.now().toString(), id).update();
    }

    void forget(long id) {
        jdbc.sql("delete from session where id = ?").param(id).update();
    }

    /** Every conversation of an agent: it was told something new, or asked to forget. */
    public void forgetOf(long agentId) {
        jdbc.sql("delete from session where agent_id = ?").param(agentId).update();
    }

    /** Every conversation of the agents that use a skill: the skill's text changed. */
    public void forgetOfSkill(long skillId) {
        jdbc.sql("delete from session where agent_id in (select id from agent where skill_id = ?)")
                .param(skillId).update();
    }

    public int countOf(long agentId) {
        return jdbc.sql("select count(*) from session where agent_id = ?").param(agentId).query(Integer.class).single();
    }

    /**
     * Ends the conversations whose issue is no longer in the agent's column, and those not used
     * for too long; then deletes the files of conversations that are gone.
     */
    public void sweep(Instant now) {
        jdbc.sql("delete from session where not exists (select 1 from agent join board_item"
                        + " on board_item.project_id = agent.project_id and board_item.column_name = agent.board_column"
                        + " where agent.id = session.agent_id and board_item.repo_id = session.repo_id"
                        + " and board_item.issue_number = session.issue_number)").update();
        jdbc.sql("delete from session where used_at < ?").param(now.minus(maxAge).toString()).update();
        // A running agent may be writing to a conversation that was just forgotten: leave the files until it is done.
        boolean idle = jdbc.sql("select count(*) from run where status = 'running'").query(Integer.class).single() == 0;
        if (idle && Files.isDirectory(home)) {
            Set<String> known = jdbc.sql("select id from session").query(Long.class).list().stream()
                    .map(String::valueOf).collect(Collectors.toSet());
            try (Stream<Path> kept = Files.list(home)) {
                kept.filter(directory -> !known.contains(directory.getFileName().toString())).forEach(SessionStore::delete);
            } catch (IOException e) {
                LOG.warn("Could not look for forgotten conversations in {}: {}", home, e.getMessage());
            }
        }
    }

    private static void delete(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> deepestFirst = files.sorted(Comparator.reverseOrder()).toList();
            for (Path file : deepestFirst) {
                Files.delete(file);
            }
        } catch (IOException | UncheckedIOException e) {
            LOG.warn("Could not delete the forgotten conversation in {}: {}", directory, e.getMessage());
        }
    }
}
