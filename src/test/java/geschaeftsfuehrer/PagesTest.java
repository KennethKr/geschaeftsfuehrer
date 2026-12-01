package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.ZonedDateTime;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.run.TestGit;

/** The dashboard and the tabs of a project: what a person sees, over real HTTP. */
class PagesTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String UNTIL_RELEASED = "while [ ! -f \"$D/go\" ] && [ ! -f \"$D/stop-requested\" ]; do sleep 0.02; done";

    @Autowired
    AgentClock clock;

    String project;
    long skill;
    long repo;

    @BeforeEach
    void projectWithASkill() {
        GITHUB.respondWithFixture(REPO + "/issues/42", "issue-found.json");
        GITHUB.respond(REPO + "/issues/42/comments", 200, Map.of(), "[]");
        GITHUB.respond("POST", REPO + "/issues/42/comments", 201, Map.of(), "{\"html_url\": \"https://github.com/c\"}");
        GITHUB.respond(REPO + "/issues", 200, Map.of(), "[]");
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[]");
        GITHUB.respond("POST", "/graphql", 200, Map.of(), board("Ready"));
        TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer");
        DOCKER.stream("stream-success.jsonl");
        project = post("/projects", "repo", "octocat/Hello-World").uri().getPath();
        post("/skills", "name", "triage", "description", "Sorts.", "instructions", "Sort it.", "model", "haiku");
        skill = jdbc.sql("select id from skill").query(Long.class).single();
        repo = jdbc.sql("select id from repo").query(Long.class).single();
    }

    // --- Navigation ---

    @Test
    void everyPageHasTheSameBarWithItsOwnSectionMarked() {
        assertThat(get("/").body()).contains("<nav class=\"top\"").containsPattern("href=\"/\" class=\"on\">Dashboard<");
        assertThat(get("/projects").body()).containsPattern("href=\"/projects\" class=\"on\">Projects<");
        assertThat(get(project).body()).containsPattern("href=\"/projects\" class=\"on\">Projects<");
        assertThat(get("/skills").body()).containsPattern("href=\"/skills\" class=\"on\">Skills<")
                .doesNotContainPattern("href=\"/projects\" class=\"on\"");
    }

    @Test
    void everyTabOfAProjectHasItsNameItsTabsAndTheCurrentOneMarked() {
        for (String tab : new String[] {"", "/agents", "/runs", "/activity", "/settings"}) {
            String page = get(project + tab).body();

            assertThat(page).as(tab)
                    .contains("<h1>octocat/Hello-World</h1>")
                    .contains("href=\"" + project + "/agents\"").contains("href=\"" + project + "/runs\"")
                    .contains("href=\"" + project + "/activity\"").contains("href=\"" + project + "/settings\"")
                    .containsPattern("href=\"" + project + tab + "\" class=\"on\">")
                    .contains(">Run a skill<");
            assertThat(page.split("class=\"on\">", -1)).as(tab).hasSize(3);
        }
        assertThat(get("/projects/999/settings").statusCode()).isEqualTo(404);
        assertThat(get("/projects/999/runs").statusCode()).isEqualTo(404);
        assertThat(get("/projects/999/board").statusCode()).isEqualTo(404);
    }

    // --- Dashboard ---

    @Test
    void anEmptyGeschaeftsfuehrerPointsToAddingAProject() {
        jdbc.sql("delete from project_repo").update();
        jdbc.sql("delete from project").update();

        assertThat(get("/").body())
                .contains("Nothing is set up yet.").contains("href=\"/projects\">Add a project<")
                .contains("Nothing is running.").contains("No runs have finished yet.")
                .doesNotContain("Needs you</h2>").doesNotContain("metric bad");
    }

    @Test
    void theDashboardShowsWhatIsRunningWithAWayToStopIt() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        HttpResponse<String> started = post(project + "/runs", "issue", "#42", "skill", "" + skill);
        String run = started.uri().getPath();

        String dashboard = get("/").body();

        assertThat(dashboard)
                .containsSubsequence("Running now</div>", ">1<", "Waiting to start")
                .contains("<span class=\"badge live\">Running</span>")
                .contains("href=\"" + run + "\"")
                .contains("triage on octocat/Hello-World#42")
                .contains("action=\"" + run + "/stop\"")
                .doesNotContain("Nothing is running.")
                .doesNotContain("Nothing is set up yet.");
        DOCKER.flag("go");
        awaitRuns();
    }

    @Test
    void finishedRunsAreListedNewestFirstWithTheirOutcomeAndCountedForToday() throws Exception {
        post(project + "/runs", "issue", "#42", "skill", "" + skill);
        awaitRuns();
        DOCKER.stream("stream-auth-failed.jsonl");
        post(project + "/runs", "skill", "" + skill);
        awaitRuns();

        String dashboard = get("/").body();

        assertThat(dashboard)
                .containsSubsequence("Runs today</div>", ">2<")
                .containsSubsequence("run-failed", "octocat/Hello-World@master", "run-succeeded", "octocat/Hello-World#42")
                .contains("manual · haiku")
                .doesNotContain("No runs have finished yet.");
    }

    @Test
    void whatOnlyAPersonCanSortOutComesFirst() {
        post(project + "/agents", "name", "Monday sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", "@weekly");
        jdbc.sql("update agent set enabled = 0, disabled_reason = 'Switched off after 3 failures in a row. The last one: no token.'").update();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 6), (?, 43, 5)").params(repo, repo).update();

        String dashboard = get("/").body();

        assertThat(dashboard)
                .contains("<div class=\"metric bad\">")
                .containsSubsequence("Needs you</div>", ">2<")
                .containsSubsequence("Needs you</h2>", "Agents could not settle octocat/Hello-World#42",
                        "passed it between them 6 times", "href=\"https://github.com/octocat/Hello-World/issues/42\"",
                        "Monday sweep switched itself off", "The last one: no token.", "href=\"" + project + "/agents\"",
                        "Running now</h2>")
                .doesNotContain("#43");
    }

    @Test
    void aBoardThatCannotBeReadNeedsAPerson() {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");

        clock.tick(ZonedDateTime.now().plusMinutes(5));

        assertThat(get("/").body())
                .contains("The board of octocat/Hello-World cannot be read")
                .contains("Could not read the board. Could not reach GitHub.")
                .contains("href=\"" + project + "/settings\"");
    }

    @Test
    void anAgentThatIsDueButHasNotStartedIsShownAsWaiting() {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");
        long agent = jdbc.sql("select id from agent").query(Long.class).single();
        long event = jdbc.sql("insert into event (project_id, repo_id, issue_number, kind, source, what, happened_at, outcome)"
                        + " select id, ?, 42, 'entered', 's', 'Moved to Ready', '2026-11-30T12:00:00Z', '' from project returning id")
                .param(repo).query(Long.class).single();
        jdbc.sql("insert into issue_wake (repo_id, issue_number, agent_id, event_id, not_before) values (?, 42, ?, ?, '2099-01-01T00:00:00Z')")
                .params(repo, agent, event).update();

        assertThat(get("/").body())
                .containsSubsequence("Waiting to start</div>", ">1<")
                .contains("<span class=\"badge wait\">Waiting</span>")
                .contains("Triage on octocat/Hello-World#42");
    }

    // --- A project's overview ---

    @Test
    void aNewProjectsOverviewSaysWhatToSetUpNext() {
        String overview = get(project).body();

        assertThat(overview)
                .contains("hx-get=\"" + project + "/board\"").contains("hx-trigger=\"load\"")
                .contains("No agents yet.").contains("No runs yet.");
        assertThat(get(project + "/board").body())
                .contains("No board is connected.").contains("href=\"" + project + "/settings\"")
                .doesNotContain("<html");
    }

    @Test
    void theOverviewNeverWaitsForGitHub() {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        GITHUB.requests().clear();

        get(project);

        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void theBoardShowsEachColumnWithItsAgentAndTheIssuesInIt() {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");

        String board = get(project + "/board").body();

        assertThat(board)
                .containsSubsequence("<div class=\"name\">Backlog</div>", ">no agent<",
                        "<div class=\"name\">Ready</div>", ">Triage<",
                        "href=\"https://github.com/octocat/Hello-World/issues/42\"", "#42 Greeting is wrong",
                        "<div class=\"name\">Done</div>", ">no agent<")
                .doesNotContain("#7 ").doesNotContain("class=\"note\"").doesNotContain("<html");
    }

    @Test
    void anIssueThatIsBeingWorkedOnOrAboutToBeSaysSoOnItsCard() throws Exception {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");
        DOCKER.agent(UNTIL_RELEASED);
        post(project + "/runs", "issue", "#42", "skill", "" + skill);

        assertThat(get(project + "/board").body())
                .contains("class=\"issue busy\"").contains("<span class=\"note\">running</span>");

        DOCKER.flag("go");
        awaitRuns();
        long agent = jdbc.sql("select id from agent").query(Long.class).single();
        long event = jdbc.sql("insert into event (project_id, repo_id, issue_number, kind, source, what, happened_at, outcome)"
                        + " select id, ?, 42, 'entered', 's', 'Moved', '2026-11-30T12:00:00Z', '' from project returning id")
                .param(repo).query(Long.class).single();
        jdbc.sql("insert into issue_wake (repo_id, issue_number, agent_id, event_id, not_before) values (?, 42, ?, ?, '2099-01-01T00:00:00Z')")
                .params(repo, agent, event).update();

        assertThat(get(project + "/board").body()).contains("<span class=\"note\">starts soon</span>");
    }

    @Test
    void aBoardThatCannotBeReadSaysSoInPlaceOfTheColumns() {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");

        assertThat(get(project + "/board").body())
                .contains("Could not read the board. Could not reach GitHub.").doesNotContain("class=\"board\"");
    }

    @Test
    void theOverviewListsAgentsWithWhatTheyAreDoingAndTheLatestFiveRuns() throws Exception {
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Developer", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "ruleStatus", "done", "ruleColumn", "Done", "model", "opus");
        post(project + "/agents", "name", "Sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", "@weekly");
        post("/agents/" + jdbc.sql("select id from agent where name = 'Sweep'").query(Long.class).single() + "/enabled", "enabled", "false");
        for (int i = 0; i < 6; i++) {
            post(project + "/runs", "skill", "" + skill);
            awaitRuns();
        }

        String overview = get(project).body();

        assertThat(overview)
                .containsSubsequence(">Developer<", "triage · opus", "issues in &quot;Ready&quot;. done → Done",
                        "<span class=\"badge ok\">Watching the board.</span>",
                        ">Sweep<", "@weekly on octocat/Hello-World", "<span class=\"badge off\">Switched off.</span>")
                .doesNotContain("No agents yet.");
        assertThat(overview.split("<span class=\"badge run-succeeded\">", -1)).hasSize(6);
        assertThat(get(project + "/runs").body().split("<span class=\"badge run-succeeded\">", -1)).hasSize(7);
    }

    @Test
    void anAgentsBadgeFollowsWhatItIsDoing() throws Exception {
        post(project + "/agents", "name", "Sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", "@weekly");
        long agent = jdbc.sql("select id from agent").query(Long.class).single();
        assertThat(get(project + "/agents").body()).containsPattern("<span class=\"badge ok\">Next: [A-Z][a-z]+ \\d");

        DOCKER.agent(UNTIL_RELEASED);
        post("/agents/" + agent + "/run");
        assertThat(get(project + "/agents").body()).contains("<span class=\"badge live\">Running now.</span>");

        DOCKER.flag("go");
        awaitRuns();
        assertThat(get(project + "/agents").body()).contains("<span class=\"badge run-succeeded\">Succeeded</span>");
    }

    private static String board(String column) {
        return "{\"data\": {\"organization\": {\"projectV2\": {\"id\": \"PVT_board7\", \"field\": {\"id\": \"PVTSSF_status\","
                + " \"options\": [{\"id\": \"a\", \"name\": \"Backlog\"}, {\"id\": \"b\", \"name\": \"Ready\"}, {\"id\": \"c\", \"name\": \"Done\"}]},"
                + " \"items\": {\"pageInfo\": {\"hasNextPage\": false}, \"nodes\": ["
                + "{\"id\": \"item-42\", \"content\": {\"__typename\": \"Issue\", \"number\": 42, \"title\": \"Greeting is wrong\","
                + " \"repository\": {\"nameWithOwner\": \"octocat/Hello-World\"}}, \"fieldValueByName\": {\"name\": \"" + column + "\","
                + " \"updatedAt\": \"2026-11-30T10:00:00Z\"}},"
                + "{\"id\": \"item-7\", \"content\": {\"__typename\": \"Issue\", \"number\": 7, \"title\": \"Someone else's\","
                + " \"repository\": {\"nameWithOwner\": \"someone/else\"}}, \"fieldValueByName\": {\"name\": \"" + column + "\","
                + " \"updatedAt\": \"2026-11-30T10:00:00Z\"}}]}}}}}";
    }
}
