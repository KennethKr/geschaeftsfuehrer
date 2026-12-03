package geschaeftsfuehrer.agent;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import geschaeftsfuehrer.project.Project;

/** What Geschäftsführer knows about boards: the last snapshot, the trail of events, and who is waiting to run. */
@Repository
public class BoardStore {

    /** An issue on a board, as last seen. */
    public record Item(String itemId, long repoId, int issueNumber, String column) {}

    /** One line of the trail. */
    record Event(long id, String repo, int issueNumber, String what, String happenedAt, String outcome) {

        public String issue() {
            return repo + "#" + issueNumber;
        }

        public String issueUrl() {
            return "https://github.com/" + repo + "/issues/" + issueNumber;
        }
    }

    /** An agent woken for an issue, not yet started. */
    public record Wake(long repoId, String repo, int issueNumber, long agentId, long eventId, String notBefore) {}

    private static final String ITEM =
            "select item_id, repo_id, issue_number, column_name as \"column\" from board_item";

    private final JdbcClient jdbc;

    BoardStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Projects worth looking at: they have a board, and a switched-on agent on one of its columns. */
    List<Project> watched() {
        return watched("");
    }

    /** The watched projects whose board is looked at between the minutes: an eager agent works on it. */
    List<Project> watchedClosely() {
        return watched(" and agent.eager = 1");
    }

    private List<Project> watched(String which) {
        return jdbc.sql("select id, name, board_url, identity from project where board_url is not null and exists"
                        + " (select 1 from agent where agent.project_id = project.id and agent.kind = 'state'"
                        + " and agent.enabled = 1" + which + ") order by id")
                .query(Project.class).list();
    }

    boolean seen(long projectId) {
        return jdbc.sql("select board_seen_at is not null from project where id = ?")
                .param(projectId).query(Boolean.class).single();
    }

    void markSeen(long projectId, Instant now) {
        jdbc.sql("update project set board_seen_at = ? where id = ?").params(now.toString(), projectId).update();
    }

    /** The last snapshot, by item id. */
    Map<String, Item> snapshot(long projectId) {
        Map<String, Item> items = new LinkedHashMap<>();
        jdbc.sql(ITEM + " where project_id = ?")
                .param(projectId).query(Item.class).list().forEach(item -> items.put(item.itemId(), item));
        return items;
    }

    void remember(long projectId, Item item) {
        jdbc.sql("insert into board_item (project_id, item_id, repo_id, issue_number, column_name)"
                        + " values (?, ?, ?, ?, ?) on conflict (project_id, item_id) do update"
                        + " set repo_id = excluded.repo_id, issue_number = excluded.issue_number,"
                        + " column_name = excluded.column_name")
                .params(projectId, item.itemId(), item.repoId(), item.issueNumber(), item.column()).update();
    }

    /** Drops items that are no longer on the board. */
    void forgetAllBut(long projectId, Set<String> itemIds) {
        for (String known : snapshot(projectId).keySet()) {
            if (!itemIds.contains(known)) {
                jdbc.sql("delete from board_item where project_id = ? and item_id = ?").params(projectId, known).update();
            }
        }
    }

    Optional<Item> item(long projectId, long repoId, int issueNumber) {
        return jdbc.sql(ITEM + ""
                        + " where project_id = ? and repo_id = ? and issue_number = ?")
                .params(projectId, repoId, issueNumber).query(Item.class).optional();
    }

    public List<Item> itemsIn(long projectId, String column) {
        return jdbc.sql(ITEM + ""
                        + " where project_id = ? and column_name = ? order by issue_number")
                .params(projectId, column).query(Item.class).list();
    }

    /** Records something noticed, once. Empty when it was already recorded. */
    public Optional<Long> record(long projectId, long repoId, int issueNumber, String kind, String source, String what,
            String happenedAt, String outcome) {
        return jdbc.sql("insert or ignore into event (project_id, repo_id, issue_number, kind, source, what,"
                        + " happened_at, outcome) values (?, ?, ?, ?, ?, ?, ?, ?) returning id")
                .params(projectId, repoId, issueNumber, kind, source, what, happenedAt, outcome)
                .query(Long.class).optional();
    }

    void outcome(long eventId, String outcome) {
        jdbc.sql("update event set outcome = ? where id = ?").params(outcome, eventId).update();
    }

    /** The trail, newest first. */
    public List<Event> events(long projectId) {
        return jdbc.sql("select event.id, repo.owner || '/' || repo.name as repo, event.issue_number, event.what,"
                        + " event.happened_at, event.outcome from event join repo on repo.id = event.repo_id"
                        + " where event.project_id = ? order by event.id desc limit 200")
                .param(projectId).query(Event.class).list();
    }

    /** Wakes an agent for an issue; a wake already there is replaced, so the wait starts again. */
    void wake(long repoId, int issueNumber, long agentId, long eventId, Instant notBefore) {
        jdbc.sql("insert into issue_wake (repo_id, issue_number, agent_id, event_id, not_before)"
                        + " values (?, ?, ?, ?, ?) on conflict (repo_id, issue_number) do update"
                        + " set agent_id = excluded.agent_id, event_id = excluded.event_id,"
                        + " not_before = excluded.not_before")
                .params(repoId, issueNumber, agentId, eventId, notBefore.toString()).update();
    }

    /** Wakes the agent for an issue with no wait: an agent handed it over, or a person asked for it. */
    public void wakeNow(long eventId, Agent agent, long repoId, int issueNumber, Instant now) {
        wake(repoId, issueNumber, agent.id(), eventId, now);
        outcome(eventId, agent.name() + " starts as soon as there is a free slot.");
    }

    /**
     * An agent moved an issue on a moment ago.
     *
     * @param column the column the issue is in now
     */
    public record HandOver(long id, long agentId, int issue, String column) {}

    /** The moves agents made in a project since a moment, given as an ISO instant, oldest first. */
    public List<HandOver> handOvers(long projectId, String since) {
        return jdbc.sql("select event.id, run.agent_id, event.issue_number as issue, board_item.column_name as \"column\""
                        + " from event join run on event.source = 'run-' || run.id"
                        + " join board_item on board_item.project_id = event.project_id"
                        + " and board_item.repo_id = event.repo_id and board_item.issue_number = event.issue_number"
                        + " where event.project_id = ? and event.kind = 'moved' and event.seen_at >= ?"
                        + " and run.agent_id is not null and event.outcome <> ''"
                        + " and event.outcome not like 'Not moved%' order by event.id")
                .params(projectId, since).query(HandOver.class).list();
    }

    /** Every wake, the one that has waited longest first. */
    public List<Wake> wakes() {
        return jdbc.sql("select issue_wake.repo_id, repo.owner || '/' || repo.name as repo, issue_wake.issue_number,"
                        + " issue_wake.agent_id, issue_wake.event_id, issue_wake.not_before"
                        + " from issue_wake join repo on repo.id = issue_wake.repo_id order by issue_wake.not_before")
                .query(Wake.class).list();
    }

    void asleep(long repoId, int issueNumber) {
        jdbc.sql("delete from issue_wake where repo_id = ? and issue_number = ?").params(repoId, issueNumber).update();
    }

    /** An issue agents have passed between them as often as they may. */
    public record Stuck(long projectId, String repo, int issueNumber) {

        public String issue() {
            return repo + "#" + issueNumber;
        }

        public String issueUrl() {
            return "https://github.com/" + repo + "/issues/" + issueNumber;
        }
    }

    /** Issues that have reached the limit on moves by agents and wait for a person. */
    public List<Stuck> stuck(int maxHops) {
        return jdbc.sql("select project_repo.project_id, repo.owner || '/' || repo.name as repo, issue_hops.issue_number"
                        + " from issue_hops join repo on repo.id = issue_hops.repo_id"
                        + " join project_repo on project_repo.repo_id = repo.id where issue_hops.hops >= ?"
                        + " order by issue_hops.issue_number")
                .param(maxHops).query(Stuck.class).list();
    }

    int hops(long repoId, int issueNumber) {
        return jdbc.sql("select hops from issue_hops where repo_id = ? and issue_number = ?")
                .params(repoId, issueNumber).query(Integer.class).optional().orElse(0);
    }

    void hopped(long repoId, int issueNumber) {
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, ?, 1)"
                        + " on conflict (repo_id, issue_number) do update set hops = hops + 1")
                .params(repoId, issueNumber).update();
    }

    /** A person has touched the issue: agents may pass it between them afresh. */
    void touchedByAPerson(long repoId, int issueNumber) {
        jdbc.sql("delete from issue_hops where repo_id = ? and issue_number = ?").params(repoId, issueNumber).update();
    }

    Optional<String> commentsSeenTo(long repoId) {
        return jdbc.sql("select comments_seen_to from repo where id = ?").param(repoId).query(String.class).optional();
    }

    void commentsSeenTo(long repoId, String instant) {
        jdbc.sql("update repo set comments_seen_to = ? where id = ?").params(instant, repoId).update();
    }

    /** An agent's rules: the status its run ends with, lower-cased, to the column the issue then goes to. */
    public Map<String, String> rules(long agentId) {
        Map<String, String> rules = new LinkedHashMap<>();
        jdbc.sql("select status, column_name from agent_rule where agent_id = ? order by rowid")
                .param(agentId)
                .query((row, n) -> Map.entry(row.getString("status"), row.getString("column_name")))
                .list().forEach(rule -> rules.put(rule.getKey(), rule.getValue()));
        return rules;
    }

    public void rules(long agentId, Map<String, String> rules) {
        jdbc.sql("delete from agent_rule where agent_id = ?").param(agentId).update();
        rules.forEach((status, column) -> jdbc.sql("insert into agent_rule (agent_id, status, column_name)"
                + " values (?, ?, ?)").params(agentId, status, column).update());
    }
}
