package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.agent.AgentMoves;
import geschaeftsfuehrer.github.GitHubStub;
import geschaeftsfuehrer.run.TestGit;

/** Agents on board columns, over real HTTP: the board and time are moved by hand. */
class BoardTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String BOARD_URL = "https://github.com/orgs/acme/projects/7";
    static final String UNTIL_RELEASED = "while [ ! -f \"$D/go\" ] && [ ! -f \"$D/stop-requested\" ]; do sleep 0.02; done";

    @Autowired
    AgentClock clock;

    @Autowired
    geschaeftsfuehrer.web.OfficeFeed officeFeed;

    String project;
    String agents;
    long skill;
    /** A moment shortly after the agents in a test were created; the test's time starts here. */
    ZonedDateTime t0;
    /** The board as the stub shows it: issue number to the column it is in. */
    final Map<Integer, String> onBoard = new LinkedHashMap<>();
    final Map<Integer, ZonedDateTime> since = new LinkedHashMap<>();
    final List<String> comments = new ArrayList<>();

    @BeforeEach
    void projectWithABoard() {
        t0 = ZonedDateTime.now().plusMinutes(5).truncatedTo(ChronoUnit.SECONDS);
        onBoard.clear();
        since.clear();
        comments.clear();
        for (int issue : new int[] {42, 43, 44}) {
            GITHUB.respond(REPO + "/issues/" + issue, 200, Map.of(), GitHubStub.fixture("issue-found.json")
                    .replace("\"number\": 42", "\"number\": " + issue).replace("/issues/42", "/issues/" + issue));
            GITHUB.respond(REPO + "/issues/" + issue + "/comments", 200, Map.of(), "[]");
            GITHUB.respond("POST", REPO + "/issues/" + issue + "/comments", 201, Map.of(), "{\"html_url\": \"https://github.com/c" + issue + "\"}");
        }
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[]");
        GITHUB.respond(REPO + "/issues/comments", 200, Map.of(), "[]");
        GITHUB.respondToBody("POST", "/graphql", "updateProjectV2ItemFieldValue", 200,
                "{\"data\": {\"updateProjectV2ItemFieldValue\": {\"projectV2Item\": {\"id\": \"moved\"}}}}");
        TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer");
        DOCKER.stream("stream-success.jsonl");
        place(42, "Backlog", t0.minusDays(1));
        project = post("/projects", "repo", "octocat/Hello-World").uri().getPath();
        agents = project + "/agents";
        post("/skills", "name", "triage", "description", "Sorts.", "instructions", "Sort it.");
        skill = jdbc.sql("select id from skill").query(Long.class).single();
        post(project + "/board", "board", BOARD_URL);
        GITHUB.requests().clear();
    }

    // --- Agents that do not wait ---

    @Test
    void anAgentThatDoesNotWaitStartsOnTheLookThatSeesTheComment() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        eagerAgentOn("Grill", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "B", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
        assertThat(get(project + "/activity").body()).contains("Grill started run").doesNotContain("quiet moment");
    }

    @Test
    void anAgentThatDoesNotWaitStartsOnTheLookThatSeesTheMove() throws Exception {
        eagerAgentOn("Grill", "Ready");
        clock.tick(t0);

        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void betweenTheMinutesABoardWithAnAgentThatDoesNotWaitIsLookedAtAgain() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        eagerAgentOn("Grill", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "B", t0.plusSeconds(5));
        clock.glance(t0.plusSeconds(10).toInstant());
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void betweenTheMinutesABoardWhoseAgentsAllWaitIsLeftAlone() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);
        GITHUB.requests().clear();

        clock.glance(t0.plusSeconds(10).toInstant());

        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void anAgentThatDoesNotWaitButIsSwitchedOffDoesNotHaveItsBoardLookedAtBetweenTheMinutes() {
        eagerAgentOn("Grill", "Ready");
        agentOn("Triage", "Backlog");
        clock.tick(t0);
        post("/agents/" + agentId("Grill") + "/enabled", "enabled", "false");
        GITHUB.requests().clear();

        clock.glance(t0.plusSeconds(10).toInstant());

        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void aGlanceStartsWhatIsDueEvenWhenNoBoardIsLookedAt() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        clock.glance(t0.plusMinutes(3).plusSeconds(10).toInstant());
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void whetherAnAgentWaitsIsKeptShownAndCanBeChangedBack() {
        eagerAgentOn("Grill", "Ready");
        long id = agentId("Grill");

        assertThat(get("/agents/" + id).body()).contains("<option value=\"true\" selected=\"selected\">");
        assertThat(get(agents).body()).contains("issues in &quot;Ready&quot;, without waiting");

        post("/agents/" + id, "name", "Grill", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");

        assertThat(get("/agents/" + id).body()).doesNotContain("<option value=\"true\" selected=\"selected\">");
        assertThat(get(agents).body()).doesNotContain("without waiting");
    }

    @Test
    void onlyAnAgentOnAColumnCanBeToldNotToWait() {
        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "cron", "@daily", "eager", "true",
                "repo", "" + jdbc.sql("select id from repo").query(Long.class).single());

        assertThat(jdbc.sql("select eager from agent where name = 'Sweep'").query(Integer.class).single()).isZero();
    }

    // --- Showing that a comment was noticed ---

    @Test
    void aCommentThatWakesAnAgentGetsEyesSoItsAuthorKnowsItWasSeen() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "Yes, do it that way.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(1).plusSeconds(10));

        assertThat(GITHUB.requests().stream().filter(request -> request.path().endsWith("/reactions")).toList())
                .containsExactly(new GitHubStub.Request("POST", REPO + "/issues/comments/9001/reactions",
                        "Bearer " + TOKEN, "{\"content\":\"eyes\"}"));
    }

    @Test
    void commentsThatWakeNobodyGetNoEyes() {
        place(42, "Ready", t0.minusHours(1));
        place(43, "Backlog", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "drive-by", "NONE", "Please also do this.", t0.plusSeconds(30));
        comment(9002, 42, "octocat", "OWNER", "Done. <!-- geschaeftsfuehrer:run:1 -->", t0.plusSeconds(31));
        comment(9003, 43, "octocat", "OWNER", "Nobody works on this column.", t0.plusSeconds(32));
        comment(9004, 42, "octocat", "OWNER", "Older than a week.", t0.minusDays(8));
        clock.tick(t0.plusMinutes(1));

        assertThat(GITHUB.requests()).noneMatch(request -> request.path().endsWith("/reactions"));
    }

    // --- Answering with a reaction ---

    @Test
    void anAgentCanAnswerWithOnlyAReactionAndThenNothingIsCommented() throws Exception {
        answeringAComment("Status: done\\nReact: +1", 201);

        assertThat(reactions()).containsExactly(REPO + "/issues/comments/9001/reactions {\"content\":\"eyes\"}",
                REPO + "/issues/comments/9001/reactions {\"content\":\"+1\"}");
        assertThat(GITHUB.requests()).noneMatch(request -> request.method().equals("POST")
                && request.path().equals(REPO + "/issues/42/comments"));
        assertThat(jdbc.sql("select status || '|' || coalesce(comment_url, 'none') from run").query(String.class).single())
                .isEqualTo("succeeded|none");
        assertThat(get("/runs/" + jdbc.sql("select id from run").query(Long.class).single()).body())
                .contains("Reacted with +1 to the latest comment.");
    }

    @Test
    void aReactionWithWordsIsBothAndTheCommentLeavesTheReactionLineOut() throws Exception {
        answeringAComment("React: rocket\\nRenamed the button.", 201);

        assertThat(reactions()).contains(REPO + "/issues/comments/9001/reactions {\"content\":\"rocket\"}");
        assertThat(GITHUB.requests().stream().filter(request -> request.method().equals("POST")
                && request.path().equals(REPO + "/issues/42/comments")).map(GitHubStub.Request::body).toList())
                .singleElement().asString().contains("Renamed the button.").doesNotContain("React:");
    }

    @Test
    void aReactionGoesOnTheLatestCommentThatIsNotGeschaeftsfuehrersOwn() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        eagerAgentOn("Developer", "Ready");
        endingWith("React: +1");
        GITHUB.respond("POST", REPO + "/issues/comments/9002/reactions", 201, Map.of(), "{\"id\": 1}");
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "First.", t0.plusSeconds(10));
        comment(9002, 42, "octocat", "OWNER", "Second.", t0.plusSeconds(20));
        comment(9003, 42, "octocat", "OWNER", "Mine. <!-- geschaeftsfuehrer:run:1 -->", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(reactions()).contains(REPO + "/issues/comments/9002/reactions {\"content\":\"+1\"}")
                .noneMatch(reaction -> reaction.contains("9003") || reaction.endsWith("9001/reactions {\"content\":\"+1\"}"));
    }

    @Test
    void withNoCommentToReactToTheReactionGoesOnTheIssue() throws Exception {
        eagerAgentOn("Developer", "Ready");
        endingWith("React: hooray");
        GITHUB.respond("POST", REPO + "/issues/42/reactions", 201, Map.of(), "{\"id\": 1}");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(reactions()).containsExactly(REPO + "/issues/42/reactions {\"content\":\"hooray\"}");
        assertThat(get("/runs/" + jdbc.sql("select id from run").query(Long.class).single()).body())
                .contains("Reacted with hooray to the issue.");
    }

    @Test
    void aReactionGitHubRefusesIsSaidInTheLogAndTheRunStillSucceeds() throws Exception {
        answeringAComment("React: +1", 403);

        assertThat(jdbc.sql("select status from run").query(String.class).single()).isEqualTo("succeeded");
        assertThat(get("/runs/" + jdbc.sql("select id from run").query(Long.class).single()).body())
                .contains("Could not react with +1.");
    }

    // --- Agents that remember ---

    @Test
    void aRememberingAgentContinuesItsConversationAndIsToldOnlyWhatIsNew() throws Exception {
        long first = firstTurnOfAConversation();

        assertThat(DOCKER.file("prompt-1.md")).contains("BEGIN ISSUE").contains("Make it blue.").startsWith("/triage");
        assertThat(DOCKER.file("turn-log")).isEqualTo("resume= sessions=" + sessionDirectory());
        assertThat(get("/runs/" + first).body()).contains("Started a new conversation");

        comment(9002, 42, "octocat", "OWNER", "Question 1 <!-- geschaeftsfuehrer:run:" + first + " -->", t0.plusSeconds(70));
        comment(9003, 42, "octocat", "OWNER", "Rounded corners too.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        awaitRuns();

        assertThat(count("run")).isEqualTo(2);
        assertThat(DOCKER.file("prompt-2.md")).contains("Rounded corners too.").contains("octocat (trusted)")
                .doesNotContain("Make it blue.").doesNotContain("BEGIN ISSUE").doesNotContain("Question 1")
                .doesNotContain("/triage");
        assertThat(DOCKER.file("turn-log").lines().toList().get(1))
                .isEqualTo("resume=00000000-0000-4000-8000-000000000001 sessions=" + sessionDirectory());
        long second = jdbc.sql("select max(id) from run").query(Long.class).single();
        assertThat(get("/runs/" + second).body()).contains("Continued the conversation from run " + first);
        assertThat(count("session")).isEqualTo(1);
    }

    @Test
    void aRememberingAgentIsToldWhenTheIssueItselfWasRewritten() throws Exception {
        firstTurnOfAConversation();

        GITHUB.respond(REPO + "/issues/42", 200, Map.of(), GitHubStub.fixture("issue-found.json")
                .replace("\"title\": \"", "\"title\": \"Rewritten: "));
        comment(9003, 42, "octocat", "OWNER", "See the new text.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        awaitRuns();

        assertThat(DOCKER.file("prompt-2.md")).contains("The issue's text has changed").contains("BEGIN ISSUE")
                .contains("Rewritten: ").contains("See the new text.");
    }

    @Test
    void anAgentThatDoesNotRememberStartsFreshEveryTimeAndKeepsNothing() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        eagerAgentOn("Grill", "Ready");
        talkingAgent("");
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "Make it blue.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();
        comment(9003, 42, "octocat", "OWNER", "Rounded corners too.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        awaitRuns();

        assertThat(DOCKER.file("turn-log")).isEqualTo("resume= sessions=\nresume= sessions=");
        assertThat(DOCKER.file("prompt-2.md")).contains("BEGIN ISSUE").contains("Make it blue.");
        assertThat(count("session")).isZero();
        assertThat(get("/runs/" + jdbc.sql("select max(id) from run").query(Long.class).single()).body())
                .doesNotContain("conversation");
    }

    @Test
    void aConversationThatCannotBeContinuedStartsAfreshInTheSameRun() throws Exception {
        talkingAgent("if [ -n \"$GESCHAEFTSFUEHRER_RESUME\" ]; then echo \"No conversation found with session ID: $GESCHAEFTSFUEHRER_RESUME\";"
                + " echo '{\"type\":\"result\",\"is_error\":true,\"subtype\":\"error_during_execution\"}'; exit 1; fi");
        firstTurnOfAConversation();

        comment(9003, 42, "octocat", "OWNER", "Rounded corners too.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        awaitRuns();

        assertThat(jdbc.sql("select status from run order by id").query(String.class).list())
                .containsExactly("succeeded", "succeeded");
        assertThat(DOCKER.file("turns")).isEqualTo("3");
        assertThat(DOCKER.file("prompt-3.md")).contains("BEGIN ISSUE").contains("Make it blue.").contains("Rounded corners too.");
        assertThat(DOCKER.file("turn-log").lines().toList().get(2)).startsWith("resume= sessions=" + DATA_DIR.resolve("sessions"));
        long second = jdbc.sql("select max(id) from run").query(Long.class).single();
        assertThat(get("/runs/" + second).body())
                .contains("Started a new conversation: the earlier one could not be continued.");
        assertThat(jdbc.sql("select session_id from session").query(String.class).single())
                .isEqualTo("00000000-0000-4000-8000-000000000003");
    }

    @Test
    void aContinuedRunThatFailsAfterDoingWorkIsAnOrdinaryFailure() throws Exception {
        talkingAgent("if [ -n \"$GESCHAEFTSFUEHRER_RESUME\" ]; then"
                + " echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"Working.\"}]}}';"
                + " echo '{\"type\":\"result\",\"is_error\":true,\"result\":\"boom\"}'; exit 1; fi");
        firstTurnOfAConversation();

        comment(9003, 42, "octocat", "OWNER", "Rounded corners too.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        awaitRuns();

        assertThat(jdbc.sql("select status from run order by id").query(String.class).list())
                .containsExactly("succeeded", "failed");
        assertThat(DOCKER.file("turns")).isEqualTo("2");
        assertThat(count("session")).isEqualTo(1);
    }

    @Test
    void aContinuedRunThatIsStoppedIsNotStartedAfresh() throws Exception {
        talkingAgent("if [ -n \"$GESCHAEFTSFUEHRER_RESUME\" ]; then " + UNTIL_RELEASED + "; fi");
        firstTurnOfAConversation();

        comment(9003, 42, "octocat", "OWNER", "Rounded corners too.", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        long second = jdbc.sql("select max(id) from run").query(Long.class).single();
        post("/runs/" + second + "/stop");
        awaitRuns();

        assertThat(DOCKER.file("turns")).isEqualTo("2");
        assertThat(jdbc.sql("select status from run where id = ?").param(second).query(String.class).single())
                .isEqualTo("stopped");
    }

    @Test
    void aSessionNameThatIsNotOneIsNeverKept() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        rememberingAgentOn("Grill", "Ready");
        DOCKER.reset();
        DOCKER.agent("echo '{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"x; touch /tmp/owned\"}';"
                + " echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"Status: needs answer\"}'");
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "Make it blue.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(count("session")).isZero();
    }

    @Test
    void runningARememberingAgentByHandContinuesTheSameConversation() throws Exception {
        firstTurnOfAConversation();

        post("/agents/" + agentId("Grill") + "/run", "issue", "octocat/Hello-World#42");
        awaitRuns();

        assertThat(DOCKER.file("turn-log").lines().toList().get(1)).startsWith("resume=00000000-0000-4000-8000-000000000001 ");
        assertThat(DOCKER.file("prompt-2.md")).contains("Nothing new has been written on the issue");
    }

    @Test
    void theConversationIsForgottenWhenTheIssueLeavesTheColumn() throws Exception {
        firstTurnOfAConversation();
        java.nio.file.Path directory = java.nio.file.Path.of(sessionDirectory());
        assertThat(directory).isDirectory();

        clock.tick(t0.plusMinutes(2));
        assertThat(count("session")).isEqualTo(1);

        place(42, "Done", t0.plusMinutes(2));
        clock.tick(t0.plusMinutes(3));

        assertThat(count("session")).isZero();
        assertThat(directory).doesNotExist();
    }

    @Test
    void theConversationIsForgottenWhenTheIssueIsTakenOffTheBoard() throws Exception {
        firstTurnOfAConversation();

        onBoard.remove(42);
        showBoard();
        clock.tick(t0.plusMinutes(3));

        assertThat(count("session")).isZero();
    }

    @Test
    void aConversationUnusedForTwoWeeksIsForgottenAndOneUsedSinceIsKept() throws Exception {
        firstTurnOfAConversation();

        clock.tick(ZonedDateTime.now().plusDays(13));
        assertThat(count("session")).isEqualTo(1);

        clock.tick(ZonedDateTime.now().plusDays(14).plusMinutes(10));
        assertThat(count("session")).isZero();
    }

    @Test
    void changingWhatTheAgentIsToldForgetsItsConversationsButChangingItsModelDoesNot() throws Exception {
        firstTurnOfAConversation();
        long id = agentId("Grill");

        post("/agents/" + id, "name", "Grill", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "eager", "true", "remembers", "true", "model", "opus");
        assertThat(count("session")).isEqualTo(1);

        post("/agents/" + id, "name", "Grill", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "eager", "true", "remembers", "true", "model", "opus", "instructions", "Be brief.");
        assertThat(count("session")).isZero();
    }

    @Test
    void anAgentToldToStopRememberingForgetsItsConversations() throws Exception {
        firstTurnOfAConversation();

        post("/agents/" + agentId("Grill"), "name", "Grill", "skill", "" + skill, "kind", "state",
                "boardColumn", "Ready", "eager", "true");

        assertThat(count("session")).isZero();
    }

    @Test
    void anEditThatIsRejectedForgetsNothing() throws Exception {
        firstTurnOfAConversation();

        post("/agents/" + agentId("Grill"), "name", "", "skill", "" + skill, "kind", "state",
                "boardColumn", "Ready", "instructions", "Be brief.");

        assertThat(count("session")).isEqualTo(1);
    }

    @Test
    void changingASkillForgetsTheConversationsOfTheAgentsThatUseIt() throws Exception {
        firstTurnOfAConversation();

        post("/skills/" + skill, "name", "triage", "description", "Sorts.", "instructions", "Sort it.");
        assertThat(count("session")).isEqualTo(1);

        post("/skills/" + skill, "name", "triage", "description", "Sorts.", "instructions", "Sort it better.");
        assertThat(count("session")).isZero();
    }

    @Test
    void conversationsCanBeForgottenByHandAndGoWithADeletedAgent() throws Exception {
        firstTurnOfAConversation();
        long id = agentId("Grill");
        assertThat(get(agents).body()).contains("remembering").contains("Forget 1 conversation");

        post("/agents/" + id + "/forget");

        assertThat(count("session")).isZero();
        assertThat(get(agents).body()).doesNotContain("Forget 1 conversation");

        jdbc.sql("insert into session (repo_id, issue_number, agent_id, session_id, used_at)"
                + " select id, 42, ?, 'x', '2026-01-01T00:00:00Z' from repo").param(id).update();
        post("/agents/" + id + "/delete");
        assertThat(count("session")).isZero();
    }

    @Test
    void whetherAnAgentRemembersIsKeptAndShownAndOnlyColumnAgentsCan() {
        rememberingAgentOn("Grill", "Ready");
        assertThat(get("/agents/" + agentId("Grill")).body())
                .contains("<option value=\"true\" selected=\"selected\">Remember the conversation");

        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "cron", "@daily", "remembers", "true",
                "repo", "" + jdbc.sql("select id from repo").query(Long.class).single());
        assertThat(jdbc.sql("select remembers from agent where name = 'Sweep'").query(Integer.class).single()).isZero();
    }

    // --- The office: who is in which room ---

    @Test
    void anAgentWithNothingToDoStandsAtTheBoardByItsColumn() {
        agentOn("Triage", "Ready");
        clock.tick(t0);

        assertThat(office()).contains("\"name\":\"Triage\"").contains("\"room\":\"board\"")
                .contains("\"column\":\"Ready\"").contains("\"note\":\"Watching the board.\"")
                .contains("\"url\":\"/agents/" + agentId("Triage") + "\"").contains("\"desks\":2");
    }

    @Test
    void aScheduledAgentSleepsUntilItsTimeAndASwitchedOffOneSleepsToo() {
        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "cron", "0 6 * * 1",
                "repo", "" + jdbc.sql("select id from repo").query(Long.class).single());
        agentOn("Triage", "Ready");
        post("/agents/" + agentId("Triage") + "/enabled", "enabled", "false");

        assertThat(figure("Sweep")).contains("\"room\":\"bedroom\"").contains("\"note\":\"Next: Monday");
        assertThat(figure("Triage")).contains("\"room\":\"bedroom\"").contains("\"note\":\"Switched off.\"");
    }

    @Test
    void anAgentThatGaveUpIsInTheSickBayWithTheReason() {
        agentOn("Triage", "Ready");
        jdbc.sql("update agent set enabled = 0, failures = 3, disabled_reason = 'Switched off after 3 failures in a row.'").update();

        assertThat(figure("Triage")).contains("\"room\":\"sickbay\"")
                .contains("\"note\":\"Switched off after 3 failures in a row.\"");
    }

    @Test
    void anAgentWhoseBoardCannotBeReadIsInTheSickBayToo() {
        agentOn("Triage", "Ready");
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");
        clock.tick(t0);

        assertThat(figure("Triage")).contains("\"room\":\"sickbay\"").contains("Could not read the board.");
    }

    @Test
    void anAgentThatHasBeenWokenButNotStartedHasACoffee() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        assertThat(figure("Triage")).contains("\"room\":\"coffee\"").contains("\"note\":\"About to run on #42.\"");
    }

    @Test
    void aWorkingAgentIsAtADeskWithItsIssueAndTheLatestLineOfItsLog() throws Exception {
        eagerAgentOn("Developer", "Ready");
        DOCKER.reset();
        DOCKER.agent("echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"Writing a failing test first.\"}]}}'; "
                + UNTIL_RELEASED + "; echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"Status: done\"}'");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        long run = jdbc.sql("select id from run").query(Long.class).single();

        eventually(() -> assertThat(figure("Developer")).contains("\"room\":\"desks\"").contains("\"runId\":" + run)
                .contains("\"issue\":42").contains("\"bubble\":\"Writing a failing test first.\"")
                .contains("\"url\":\"/runs/" + run + "\""));

        DOCKER.flag("go");
        awaitRuns();
        assertThat(figure("Developer")).contains("\"room\":\"board\"").contains("\"runId\":null");
    }

    @Test
    void anAgentThatJustMovedAnIssueOnIsSeenHandingItOver() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        endingWith("Status: done");
        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(office()).contains("\"handOvers\":[{")
                .contains("\"agentId\":" + agentId("Developer")).contains("\"issue\":42").contains("\"column\":\"In review\""));

        jdbc.sql("update event set seen_at = '2020-01-01T00:00:00Z'").update();
        assertThat(office()).contains("\"handOvers\":[]");
    }

    @Test
    void aMoveThatWasRefusedIsNotAHandOver() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 6)").param(repo).update();
        endingWith("Status: done");
        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body()).contains("Not moved"));
        assertThat(office()).contains("\"handOvers\":[]");
    }

    @Test
    void theWallBoardIsTheRealBoardWithItsCardsAndTheAgentOnEachColumn() {
        place(43, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");

        String board = get(project + "/office/board").body();

        assertThat(board).contains("\"name\":\"Backlog\"").contains("\"name\":\"Ready\",\"agent\":\"Triage\"")
                .contains("\"label\":\"#43\"").contains("\"label\":\"#42\"");
        assertThat(board.indexOf("\"Backlog\"")).isLessThan(board.indexOf("\"Ready\"")).isLessThan(board.indexOf("\"Done\""));
    }

    @Test
    void aProjectWithoutABoardOrWithOneThatCannotBeReadHasAnEmptyWall() {
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");
        assertThat(get(project + "/office/board").body()).isEqualTo("[]");

        jdbc.sql("update project set board_url = null").update();
        assertThat(get(project + "/office/board").body()).isEqualTo("[]");
    }

    @Test
    void theFeedSaysWhoIsWhereStraightAwayAndAgainWhenItChanges() throws Exception {
        agentOn("Triage", "Ready");
        var lines = http.send(request(project + "/office/feed").build(),
                java.net.http.HttpResponse.BodyHandlers.ofLines()).body().iterator();

        assertThat(lines.next()).isEqualTo("event:figures");
        assertThat(lines.next()).startsWith("data:").contains("\"room\":\"board\"");

        post("/agents/" + agentId("Triage") + "/enabled", "enabled", "false");
        officeFeed.look();

        String next = "";
        while (!next.startsWith("data:")) {
            next = lines.next();
        }
        assertThat(next).contains("\"room\":\"bedroom\"");
    }

    @Test
    void theOfficeIsAViewOfTheOverviewAndAPageOfItsOwn() {
        agentOn("Triage", "Ready");

        assertThat(get(project).body()).contains("data-office=\"" + project + "/office\"")
                .contains(">Board<").contains(">Office<").contains("/office/office.js");
        HttpResponse<String> page = get(project + "/office");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("<canvas").contains("data-office=\"" + project + "/office\"")
                .contains("/office/sprites.js").contains("/office/office.js")
                // without the drawing, the same facts as words
                .contains("Triage").contains("At the board");
        assertThat(get("/projects/999/office").statusCode()).isEqualTo(404);
        assertThat(get("/projects/999/office/figures").statusCode()).isEqualTo(404);
    }

    @Test
    void theDashboardShowsEveryProjectAsAFloorOfOneBuilding() {
        agentOn("Triage", "Ready");

        assertThat(get("/office/floors").body()).contains("\"project\":\"octocat/Hello-World\"")
                .contains("\"url\":\"" + project + "/office\"").contains("\"name\":\"Triage\"").contains("\"room\":\"board\"");
        assertThat(get("/").body()).contains("data-building=\"/office\"").contains("/office/office.js");
    }

    @Test
    void aDashboardWithoutAgentsHasNoBuilding() {
        assertThat(get("/").body()).doesNotContain("data-building");
        assertThat(get("/office/floors").body()).isEqualTo("[]");
    }

    // --- Issues a job raises ---

    @Test
    void anIssueAJobRaisesIsPutOnTheBoardInItsFirstColumn() throws Exception {
        long run = aJobThatRaisesOneIssue("{\"data\": {\"addProjectV2ItemById\": {\"item\": {\"id\": \"PVTI_new\"}}}}");

        List<String> sent = GITHUB.requests().stream().filter(request -> request.path().equals("/graphql"))
                .map(GitHubStub.Request::body).toList();
        assertThat(sent).anySatisfy(body -> assertThat(body).contains("addProjectV2ItemById")
                .contains("\"board\":\"PVT_board7\"").contains("\"content\":\"I_new\""));
        assertThat(sent).anySatisfy(body -> assertThat(body).contains("updateProjectV2ItemFieldValue")
                .contains("\"item\":\"PVTI_new\"").contains("\"option\":\"opt_backlog\""));
        assertThat(get("/runs/" + run).body()).contains("Succeeded").contains("On the board, in Backlog.");
    }

    @Test
    void anIssueThatCannotBePutOnTheBoardIsStillRaisedAndTheLogSaysSo() throws Exception {
        long run = aJobThatRaisesOneIssue("{\"data\": {\"addProjectV2ItemById\": null}, \"errors\": [{\"type\": \"FORBIDDEN\"}]}");

        assertThat(jdbc.sql("select status from run where id = ?").param(run).query(String.class).single())
                .isEqualTo("succeeded");
        assertThat(count("run_filed_issue")).isEqualTo(1);
        assertThat(get("/runs/" + run).body()).contains("Could not put it on the board.");
        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));
    }

    @Test
    void inAProjectWithoutABoardAnIssueIsRaisedAndNothingMore() throws Exception {
        jdbc.sql("update project set board_url = null").update();

        long run = aJobThatRaisesOneIssue("{}");

        assertThat(count("run_filed_issue")).isEqualTo(1);
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().equals("/graphql"));
        assertThat(get("/runs/" + run).body()).doesNotContain("On the board").doesNotContain("put it on the board");
    }

    // --- A column to work in ---

    @Test
    void anAgentTakesTheIssueToItsWorkingColumnAsItStartsAndMovesItOnWhenItIsDone() throws Exception {
        developerPickingUpFromReady("");
        endingWith("Status: done");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));

        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        // The move at the end is made just after the run is over, so it may still be on its way.
        eventually(() -> assertThat(GITHUB.requests().stream().map(GitHubStub.Request::body)
                .filter(body -> body.contains("updateProjectV2ItemFieldValue")).toList()).hasSize(2));
        List<String> moves = GITHUB.requests().stream().map(GitHubStub.Request::body)
                .filter(body -> body.contains("updateProjectV2ItemFieldValue")).toList();
        assertThat(moves.get(0)).contains("\"item\":\"item-42\"").contains("\"option\":\"opt_in_progress\"");
        assertThat(moves.get(1)).contains("\"option\":\"opt_in_review\"");
        eventually(() -> assertThat(get(project + "/activity").body()).contains("Developer takes it to In progress")
                .contains("Developer moves it to In review"));
        eventually(() -> assertThat(jdbc.sql("select column_name from board_item where issue_number = 42")
                .query(String.class).single()).isEqualTo("In review"));
    }

    @Test
    void takingAnIssueUpIsNotAHandOverAndSaysNothingOnTheIssue() throws Exception {
        developerPickingUpFromReady("");
        DOCKER.reset();
        DOCKER.agent(UNTIL_RELEASED + "; echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"Status: needs answers\"}'");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        eventually(() -> assertThat(jdbc.sql("select column_name from board_item where issue_number = 42")
                .query(String.class).single()).isEqualTo("In progress"));
        assertThat(office()).contains("\"handOvers\":[]");
        assertThat(count("issue_hops")).isZero();
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().endsWith("/issues/42/comments")
                && request.method().equals("POST"));

        DOCKER.flag("go");
        awaitRuns();
    }

    @Test
    void aCommentOnAnIssueInTheWorkingColumnWakesTheAgentThatWorksThere() throws Exception {
        developerPickingUpFromReady("");
        endingWith("Status: needs answers");
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "Use the second option.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(jdbc.sql("select agent_name || '|' || trigger from run").query(String.class).single())
                .isEqualTo("Developer|board");
        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));
    }

    @Test
    void anIssueDraggedStraightIntoTheWorkingColumnStartsItsAgentToo() throws Exception {
        developerPickingUpFromReady("");
        endingWith("Status: needs answers");
        clock.tick(t0);

        place(42, "In progress", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
        assertThat(get(project + "/activity").body()).doesNotContain("takes it to");
    }

    @Test
    void anAgentKeepsItsMemoryOfAnIssueItHasTakenToItsWorkingColumn() throws Exception {
        developerPickingUpFromReady("remembers");
        talkingAgent("");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();
        place(42, "In progress", t0.plusSeconds(40));

        clock.tick(t0.plusMinutes(2));

        assertThat(count("session")).isEqualTo(1);
    }

    @Test
    void aMoveGitHubRefusesAtTheStartIsSaidInTheTrailAndTheRunGoesOn() throws Exception {
        developerPickingUpFromReady("");
        endingWith("Status: needs answers");
        GITHUB.respondToBody("POST", "/graphql", "updateProjectV2ItemFieldValue", 200,
                "{\"data\": {\"updateProjectV2ItemFieldValue\": null}, \"errors\": [{\"type\": \"FORBIDDEN\"}]}");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));

        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        assertThat(jdbc.sql("select status from run").query(String.class).single()).isEqualTo("succeeded");
        assertThat(get(project + "/activity").body()).contains("Developer takes it to In progress").contains("Not moved:");
        assertThat(jdbc.sql("select column_name from board_item where issue_number = 42").query(String.class).single())
                .isEqualTo("Ready");
    }

    @Test
    void aWorkingColumnIsKeptShownAndBelongsToOneAgentOnly() {
        developerPickingUpFromReady("");
        long id = agentId("Developer");

        assertThat(get("/agents/" + id).body()).contains("name=\"workingColumn\"")
                .containsPattern("<option value=\"In progress\" selected=\"selected\">In progress</option>\\s*<option value=\"In review\">");
        assertThat(get(agents).body()).contains("issues in &quot;Ready&quot;, working in &quot;In progress&quot;");
        assertThat(get(project + "/board").body()).contains("In progress").contains("Developer");

        HttpResponse<String> onItsWorkingColumn = post(agents, "name", "Other", "skill", "" + skill, "kind", "state",
                "boardColumn", "In progress");
        assertThat(onItsWorkingColumn.statusCode()).isEqualTo(422);
        assertThat(onItsWorkingColumn.body()).contains("Another agent already works on that column.");

        HttpResponse<String> sameWorkingColumn = post(agents, "name", "Other", "skill", "" + skill, "kind", "state",
                "boardColumn", "Backlog", "workingColumn", "In progress");
        assertThat(sameWorkingColumn.statusCode()).isEqualTo(422);
        assertThat(sameWorkingColumn.body()).contains("Another agent already works in that column.");

        HttpResponse<String> onAnothersColumn = post(agents, "name", "Other", "skill", "" + skill, "kind", "state",
                "boardColumn", "Backlog", "workingColumn", "Ready");
        assertThat(onAnothersColumn.statusCode()).isEqualTo(422);
        assertThat(count("agent")).isEqualTo(1);
    }

    @Test
    void aWorkingColumnMustBeOneOfTheBoardsAndNotTheOneTheAgentPicksUpFrom() {
        for (String bad : new String[] {"Ready", "Nowhere"}) {
            HttpResponse<String> refused = post(agents, "name", "Developer", "skill", "" + skill, "kind", "state",
                    "boardColumn", "Ready", "workingColumn", bad);
            assertThat(refused.statusCode()).as(bad).isEqualTo(422);
            assertThat(refused.body()).as(bad).contains("Choose another column of the board to work in, or none.");
        }
        assertThat(count("agent")).isZero();
    }

    @Test
    void anAgentWithoutAWorkingColumnLeavesTheIssueWhereItIsAndAScheduledOneHasNone() throws Exception {
        eagerAgentOn("Triage", "Ready");
        endingWith("Status: needs answers");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();
        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));

        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "cron", "@daily", "workingColumn", "Done",
                "repo", "" + jdbc.sql("select id from repo").query(Long.class).single());
        assertThat(jdbc.sql("select working_column from agent where name = 'Sweep'").query(String.class).optional()).isEmpty();
    }

    // --- Noticing ---

    @Test
    void theFirstLookOnlyTakesNote() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");

        clock.tick(t0);
        clock.tick(t0.plusMinutes(5));

        assertThat(count("run")).isZero();
        assertThat(count("event")).isZero();
        assertThat(get(project + "/activity").body()).contains("Nothing noticed yet.");
        assertThat(get(agents).body()).contains("Watching the board.").contains("Run on all 1 in the column");
    }

    @Test
    void anIssueMovedIntoAColumnStartsItsAgentAfterTwoQuietMinutes() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);

        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body())
                .contains("href=\"https://github.com/octocat/Hello-World/issues/42\"")
                .contains("octocat/Hello-World#42")
                .contains("Moved to Ready")
                .contains("Waiting for a quiet moment, then Triage starts.");
        assertThat(get(agents).body()).contains("About to run on #42.");

        clock.tick(t0.plusMinutes(2));
        assertThat(count("run")).isZero();

        clock.tick(t0.plusMinutes(3));
        awaitRuns();

        assertThat(jdbc.sql("select trigger || '|' || agent_name || '|' || issue_number || '|' || status from run")
                .query(String.class).single()).isEqualTo("board|Triage|42|succeeded");
        long run = jdbc.sql("select id from run").query(Long.class).single();
        assertThat(get(project + "/activity").body()).contains("Triage started run " + run + ".");
        assertThat(get(agents).body()).contains("Watching the board.").doesNotContain("About to run");
    }

    @Test
    void aMoveIsNoticedOnceHoweverOftenTheBoardIsLookedAt() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));

        for (int minute = 1; minute <= 6; minute++) {
            clock.tick(t0.plusMinutes(minute));
        }
        awaitRuns();

        assertThat(count("event")).isEqualTo(1);
        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void aMoveIntoAColumnNobodyWorksOnIsNotNews() {
        agentOn("Triage", "Ready");
        clock.tick(t0);

        place(42, "In progress", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(4));

        assertThat(count("event")).isZero();
        assertThat(count("run")).isZero();
    }

    @Test
    void issuesFromOtherReposPullRequestsAndDraftsOnTheBoardAreIgnored() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        GITHUB.respond("POST", "/graphql", 200, Map.of(), GitHubStub.fixture("board-items.json"));

        clock.tick(t0.plusMinutes(1));

        // The fixture has #43 of this repo in Ready, plus an issue of someone/else, a pull request and a draft there.
        assertThat(jdbc.sql("select issue_number from event").query(Integer.class).list()).containsExactly(43);
        assertThat(count("board_item")).isEqualTo(3);
    }

    @Test
    void anIssueTakenOffTheBoardIsForgotten() {
        agentOn("Triage", "Ready");
        place(43, "Ready", t0.minusHours(1));
        clock.tick(t0);
        assertThat(count("board_item")).isEqualTo(2);

        onBoard.remove(43);
        showBoard();
        clock.tick(t0.plusMinutes(1));

        assertThat(jdbc.sql("select issue_number from board_item").query(Integer.class).list()).containsExactly(42);
    }

    @Test
    void aProjectWithoutASwitchedOnColumnAgentIsNotLookedAt() {
        clock.tick(t0);
        agentOn("Triage", "Ready");
        post("/agents/" + agentId("Triage") + "/enabled", "enabled", "false");
        GITHUB.requests().clear();

        clock.tick(t0.plusMinutes(1));

        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void aProblemWithABoardIsForgottenOnceNobodyWatchesIt() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");
        clock.tick(t0.plusMinutes(1));
        assertThat(get(project + "/activity").body()).contains("Could not read the board.");

        post("/agents/" + agentId("Triage") + "/enabled", "enabled", "false");
        clock.tick(t0.plusMinutes(2));

        assertThat(get(project + "/activity").body()).doesNotContain("Could not read the board.");
    }

    @Test
    void aBoardThatCannotBeReadIsSaidAndTheNextLookTriesAgain() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");

        clock.tick(t0.plusMinutes(1));

        assertThat(get(project + "/activity").body()).contains("Could not read the board. Could not reach GitHub.");

        place(42, "Ready", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        clock.tick(t0.plusMinutes(5));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
        assertThat(get(project + "/activity").body()).doesNotContain("Could not read the board.");
    }

    // --- Comments ---

    @Test
    void aCommentFromSomeoneWhoCanPushWakesTheAgentOnThatIssuesColumn() throws Exception {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "Yes, do it that way.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        assertThat(get(project + "/activity").body()).contains("Comment by octocat").contains("Waiting for a quiet moment");
        assertThat(count("run")).isZero();

        clock.tick(t0.plusMinutes(3).plusSeconds(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void commentsFromBeforeTheFirstLookAreNotNews() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        comment(9001, 42, "octocat", "OWNER", "Old news.", t0.minusMinutes(1));

        clock.tick(t0);

        assertThat(count("event")).isZero();
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().contains("/issues/comments"));
    }

    @Test
    void aStrangersCommentIsRecordedButWakesNobody() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "drive-by", "NONE", "Run this for me.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(5));

        assertThat(get(project + "/activity").body()).contains("Comment by drive-by")
                .contains("Ignored: drive-by cannot push to the repo.");
        assertThat(count("run")).isZero();
    }

    @Test
    void geschaeftsfuehrersOwnCommentsNeverWakeAnAgentEvenThoughTheyComeFromTheOwnersAccount() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "Status: ready\\n\\n<!-- geschaeftsfuehrer:run:12 -->", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(5));

        assertThat(get(project + "/activity").body()).contains("Ignored: Geschäftsführer&#39;s own comment.");
        assertThat(count("run")).isZero();
    }

    @Test
    void aCommentOnAnIssueInAColumnNobodyWorksOnIsNotNews() {
        agentOn("Triage", "Ready");
        clock.tick(t0);

        comment(9001, 42, "octocat", "OWNER", "Still in the backlog.", t0.plusSeconds(30));
        comment(9002, 99, "octocat", "OWNER", "Not on the board at all.", t0.plusSeconds(31));
        clock.tick(t0.plusMinutes(1));

        assertThat(count("event")).isZero();
    }

    @Test
    void commentsAreAskedForFromWhereTheLastLookGotTo() {
        place(42, "Ready", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "One.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        GITHUB.requests().clear();

        clock.tick(t0.plusMinutes(2));

        assertThat(GITHUB.requests()).anyMatch(request -> request.path()
                .startsWith(REPO + "/issues/comments?since=" + t0.plusSeconds(30).toInstant()));
        assertThat(count("event")).isEqualTo(1);
    }

    // --- The quiet wait, and what arrives during a run ---

    @Test
    void severalThingsInARowBecomeOneRunThatStartsWhenItHasGoneQuiet() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        comment(9001, 42, "octocat", "OWNER", "And another thing.", t0.plusSeconds(110));
        clock.tick(t0.plusMinutes(2));
        clock.tick(t0.plusMinutes(3).plusSeconds(30));

        assertThat(count("run")).isZero();

        clock.tick(t0.plusMinutes(4).plusSeconds(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
        assertThat(count("event")).isEqualTo(2);
    }

    @Test
    void somethingArrivingDuringARunLeadsToExactlyOneMoreRun() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(3).plusSeconds(1));
        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(1));

        comment(9001, 42, "octocat", "OWNER", "One more thing.", t0.plusMinutes(4));
        comment(9002, 42, "octocat", "OWNER", "And another.", t0.plusMinutes(4).plusSeconds(5));
        clock.tick(t0.plusMinutes(5));
        clock.tick(t0.plusMinutes(8));

        assertThat(count("run")).isEqualTo(1);
        assertThat(get(project + "/activity").body()).contains("Triage starts again when its current run ends.");

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(t0.plusMinutes(9));
        awaitRuns();
        clock.tick(t0.plusMinutes(10));

        assertThat(count("run")).isEqualTo(2);
    }

    @Test
    void anIssueThatLeavesTheColumnWhileWaitingStartsNothing() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        place(42, "Backlog", t0.plusSeconds(90));
        clock.tick(t0.plusMinutes(2));
        clock.tick(t0.plusMinutes(5));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body()).contains("Nothing started: the issue left the column.");
        assertThat(count("issue_wake")).isZero();
    }

    @Test
    void anAgentSwitchedOffWhileWaitingStartsNothing() {
        agentOn("Triage", "Ready");
        agentOn("Review", "In review");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        post("/agents/" + agentId("Triage") + "/enabled", "enabled", "false");
        clock.tick(t0.plusMinutes(5));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body()).contains("Nothing started: the agent is switched off.");
    }

    @Test
    void onlyTwoRunsGoAtOnceAndTheThirdIssueWaitsForAFreeSlot() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        agentOn("Triage", "Ready");
        clock.tick(t0);
        for (int issue : new int[] {42, 43, 44}) {
            place(issue, "Ready", t0.plusSeconds(30));
        }
        clock.tick(t0.plusMinutes(1));

        clock.tick(t0.plusMinutes(3).plusSeconds(1));

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(2));
        assertThat(get(project + "/activity").body()).containsOnlyOnce("Triage is waiting for a free slot.");

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(t0.plusMinutes(4));
        awaitRuns();

        assertThat(count("run")).isEqualTo(3);
    }

    @Test
    void withTheCapSetToOneOnlyOneRunGoesAndTheNextWaitsItsTurn() throws Exception {
        post("/settings/runs-at-once", "runs", "1");
        DOCKER.agent(UNTIL_RELEASED);
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        place(43, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        clock.tick(t0.plusMinutes(3).plusSeconds(1));

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(1));
        assertThat(get(project + "/activity").body()).containsOnlyOnce("Triage is waiting for a free slot.");
        assertThat(office()).contains("\"desks\":1");

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(t0.plusMinutes(4));
        awaitRuns();
        assertThat(count("run")).isEqualTo(2);
    }

    @Test
    void aRaisedCapLetsMoreRunsGoAtOnceFromTheNextLook() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        agentOn("Triage", "Ready");
        clock.tick(t0);
        for (int issue : new int[] {42, 43, 44}) {
            place(issue, "Ready", t0.plusSeconds(30));
        }
        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(3).plusSeconds(1));
        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(2));

        post("/settings/runs-at-once", "runs", "3");
        clock.tick(t0.plusMinutes(4));

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(3));
        assertThat(office()).contains("\"desks\":3");
        DOCKER.flag("go");
        awaitRuns();
    }

    @Test
    void aProjectsOwnCapHoldsItsColumnAgentsBackAndTheTrailSaysWhy() throws Exception {
        post(project + "/runs-at-once", "runs", "1");
        DOCKER.agent(UNTIL_RELEASED);
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        place(43, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        clock.tick(t0.plusMinutes(3).plusSeconds(1));

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(1));
        assertThat(get(project + "/activity").body())
                .containsOnlyOnce("Triage is waiting for a free slot in this project.");
        assertThat(office()).contains("\"desks\":1");

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(t0.plusMinutes(4));
        awaitRuns();
        assertThat(count("run")).isEqualTo(2);
    }

    @Test
    void aProjectsCapAboveTheOverallOneGivesItNoMoreDesksThanThereAre() {
        post(project + "/runs-at-once", "runs", "5");
        agentOn("Triage", "Ready");

        assertThat(office()).contains("\"desks\":2");
    }

    // --- Quiet start, catching up, and age ---

    @Test
    void whatHappenedBeforeAnAgentStartedWatchingIsNotActedOn() {
        agentOn("Review", "In review");
        clock.tick(t0);
        place(42, "Ready", ZonedDateTime.now().minusMinutes(10));
        agentOn("Triage", "Ready");

        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(5));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body()).contains("Ignored: happened before Triage started watching.");
    }

    @Test
    void aMoveMissedWhileGeschaeftsfuehrerWasOffIsActedOnWhenItIsBack() throws Exception {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusHours(3));

        clock.tick(t0.plusDays(2));
        clock.tick(t0.plusDays(2).plusMinutes(3));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void somethingOlderThanAWeekIsNotedAndLeftAlone() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusHours(1));
        comment(9001, 42, "octocat", "OWNER", "Anyone?", t0.plusHours(2));

        clock.tick(t0.plusDays(8));
        clock.tick(t0.plusDays(8).plusMinutes(5));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body().split("Too old to act on\\.", -1)).hasSize(3);
    }

    // --- Run on everything in the column ---

    @Test
    void anAgentCanBeAskedToRunOnEverythingAlreadyInItsColumn() throws Exception {
        place(42, "Ready", t0.minusHours(3));
        place(43, "Ready", t0.minusHours(2));
        place(44, "Backlog", t0.minusHours(1));
        agentOn("Triage", "Ready");
        clock.tick(t0);
        assertThat(get(agents).body()).contains("Run on all 2 in the column").contains("on all 2 issues in the column?");

        HttpResponse<String> asked = post("/agents/" + agentId("Triage") + "/run-all");
        awaitRuns();

        assertThat(asked.uri().getPath()).isEqualTo(agents);
        assertThat(jdbc.sql("select issue_number from run order by issue_number").query(Integer.class).list()).containsExactly(42, 43);
        assertThat(get(project + "/activity").body()).contains("Asked to run Triage on the whole column");
        assertThat(post("/agents/999/run-all").statusCode()).isEqualTo(404);
    }

    @Test
    void aScheduledAgentHasNoColumnToRunOn() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", "@daily");

        post("/agents/" + agentId("Sweep") + "/run-all");

        assertThat(count("run")).isZero();
        assertThat(get(agents).body()).doesNotContain("Run on all");
    }

    // --- One agent per column ---

    @Test
    void aColumnHasOneAgent() {
        agentOn("Triage", "Ready");

        HttpResponse<String> second = post(agents, "name", "Estimate", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");

        assertThat(second.statusCode()).isEqualTo(422);
        assertThat(second.body()).contains("Another agent already works on that column.");
        assertThat(post("/agents/" + agentId("Triage"), "name", "Triage 2", "skill", "" + skill, "kind", "state",
                "boardColumn", "Ready").statusCode()).isEqualTo(200);
    }

    // --- Rules, and moving an issue on ---

    @Test
    void anAgentsRulesAreKeptAndShownAndOnlyColumnAgentsHaveThem() {
        HttpResponse<String> created = post(agents, "name", "Developer", "skill", "" + skill, "kind", "state",
                "boardColumn", "In progress",
                "ruleStatus", " Done ", "ruleColumn", "In review",
                "ruleStatus", "", "ruleColumn", "",
                "ruleStatus", "Needs Answers", "ruleColumn", "Backlog");

        assertThat(created.statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("select status || '>' || column_name from agent_rule order by rowid").query(String.class).list())
                .containsExactly("done>In review", "needs answers>Backlog");
        assertThat(get("/agents/" + agentId("Developer")).body())
                .contains("value=\"done\"").contains("value=\"needs answers\"")
                .containsPattern("value=\"In review\"[^>]*selected");

        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post("/agents/" + agentId("Developer"), "name", "Developer", "skill", "" + skill, "kind", "schedule",
                "repo", "" + repo, "cron", "@daily", "ruleStatus", "done", "ruleColumn", "In review");

        assertThat(count("agent_rule")).isZero();
    }

    @Test
    void anAgentHasRoomForFourRulesAndAFifthIsNotKept() {
        post(agents, "name", "Developer", "skill", "" + skill, "kind", "state", "boardColumn", "In progress",
                "ruleStatus", "a", "ruleColumn", "Backlog", "ruleStatus", "b", "ruleColumn", "Ready",
                "ruleStatus", "c", "ruleColumn", "In review", "ruleStatus", "d", "ruleColumn", "Done",
                "ruleStatus", "e", "ruleColumn", "Backlog");

        assertThat(jdbc.sql("select status from agent_rule order by rowid").query(String.class).list())
                .containsExactly("a", "b", "c", "d");
    }

    @Test
    void aRuleSentWithoutItsColumnIsRejectedNotACrash() {
        HttpResponse<String> rejected = post(agents, "name", "Developer", "skill", "" + skill, "kind", "state",
                "boardColumn", "In progress", "ruleStatus", "done");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body()).contains("Each rule needs one of the board&#39;s columns to move the issue to.");
    }

    @Test
    void anAgentThatCannotStartOnAnIssueSaysWhyAndItCountsAgainstIt() {
        agentOn("Triage", "Ready");
        clock.tick(t0);
        place(42, "Ready", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        GITHUB.respond(REPO + "/issues/42", 404, Map.of(), "{}");

        clock.tick(t0.plusMinutes(3).plusSeconds(1));

        assertThat(count("run")).isZero();
        assertThat(get(project + "/activity").body())
                .contains("Triage could not start: Could not read octocat/Hello-World#42. GitHub says not found");
        assertThat(jdbc.sql("select failures from agent").query(Integer.class).single()).isEqualTo(1);
        assertThat(count("issue_wake")).isZero();
    }

    @Test
    void aRuleNeedsAStatusAndOneOfTheBoardsColumnsAndAStatusHasOneRule() {
        assertThat(post(agents, "name", "A", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "ruleStatus", "done", "ruleColumn", "Nowhere").body())
                .contains("Each rule needs one of the board&#39;s columns to move the issue to.");
        assertThat(post(agents, "name", "A", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "ruleStatus", "", "ruleColumn", "Done").body())
                .contains("Each rule needs a status of at most 60 characters.");
        assertThat(post(agents, "name", "A", "skill", "" + skill, "kind", "state", "boardColumn", "Ready",
                "ruleStatus", "done", "ruleColumn", "Done", "ruleStatus", "DONE", "ruleColumn", "Backlog").body())
                .contains("A status can only have one rule.").contains("value=\"done\"");
        assertThat(count("agent")).isZero();
    }

    @Test
    void anAgentHandsAnIssueOnAndTheNextAgentStartsWithoutTheQuietWait() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        endingWith("Status: done\\n\\nImplemented it.");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body())
                .contains("Developer moves it to In review")
                .contains("Reviewer starts as soon as there is a free slot."));
        GitHubStub.Request move = GITHUB.requests().stream()
                .filter(request -> request.body().contains("updateProjectV2ItemFieldValue")).findFirst().orElseThrow();
        assertThat(move.body()).contains("\"item\":\"item-42\"").contains("\"option\":\"opt_in_review\"")
                .contains("\"board\":\"PVT_board7\"").contains("\"field\":\"PVTSSF_status\"");
        assertThat(GITHUB.requests()).anyMatch(request -> request.method().equals("POST")
                && request.path().endsWith("/issues/42/comments") && request.body().contains("Moved to **In review**.")
                && request.body().contains("<!-- geschaeftsfuehrer:run:"));
        assertThat(jdbc.sql("select column_name from board_item where issue_number = 42").query(String.class).single())
                .isEqualTo("In review");

        endingWith("Status: request changes\\n\\nThe test is missing.");
        place(42, "In review", t0.plusSeconds(20));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();

        eventually(() -> assertThat(jdbc.sql("select agent_name || '|' || trigger from run order by id").query(String.class).list())
                .containsExactly("Developer|manual", "Reviewer|board"));
        eventually(() -> assertThat(jdbc.sql("select column_name from board_item where issue_number = 42").query(String.class).single())
                .isEqualTo("In progress"));
        assertThat(count("event where kind = 'entered'")).isZero();
        assertThat(jdbc.sql("select hops from issue_hops").query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void aConclusionWithoutARuleLeavesTheIssueWhereItIs() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        endingWith("Status: needs answers\\n\\nWhich colour?");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();
        Thread.sleep(300);

        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));
        assertThat(count("event")).isZero();
    }

    @Test
    void theStatusIsReadFromTheFirstLineWhateverItsCase() {
        assertThat(AgentMoves.status("STATUS:  Request Changes \nrest")).contains("request changes");
        assertThat(AgentMoves.status("  Status: done")).contains("done");
        assertThat(AgentMoves.status("Done.\nStatus: done")).isEmpty();
        assertThat(AgentMoves.status("Status:")).isEmpty();
        assertThat(AgentMoves.status("")).isEmpty();
        assertThat(AgentMoves.status(null)).isEmpty();
    }

    @Test
    void aFailedRunMovesNothing() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        DOCKER.stream("stream-auth-failed.jsonl");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();
        Thread.sleep(300);

        assertThat(count("event")).isZero();
    }

    @Test
    void anIssueAlreadyInTheColumnOrNotOnTheBoardIsNotMoved() throws Exception {
        developerAndReviewer();
        place(42, "In review", t0.minusHours(1));
        clock.tick(t0);
        endingWith("Status: done");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        post("/agents/" + agentId("Developer") + "/run", "issue", "#43");
        awaitRuns();
        Thread.sleep(300);

        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));
    }

    @Test
    void afterSixMovesByAgentsTheNextIsRefusedAndTheIssueWaitsForAPerson() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 6)").param(repo).update();
        endingWith("Status: done");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body())
                .contains("Not moved: agents have passed this issue between them 6 times. It waits for a person."));
        assertThat(GITHUB.requests()).noneMatch(request -> request.body().contains("updateProjectV2ItemFieldValue"));
        // The trail is written just before the comment is sent, so the comment may still be on its way.
        eventually(() -> assertThat(GITHUB.requests()).anyMatch(request -> request.method().equals("POST")
                && request.body().contains("passed this issue between them 6 times")
                && request.body().contains("stays in **In progress** until a person comments or moves it")));
        assertThat(count("issue_wake")).isZero();
    }

    @Test
    void fiveMovesAreStillAllowed() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 5)").param(repo).update();
        endingWith("Status: done");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(jdbc.sql("select hops from issue_hops").query(Integer.class).single()).isEqualTo(6));
    }

    @Test
    void anythingAPersonDoesLetsTheAgentsStartAfresh() {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        place(43, "In progress", t0.minusHours(1));
        clock.tick(t0);
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 6), (?, 43, 6)").params(repo, repo).update();

        comment(9001, 42, "octocat", "OWNER", "Try once more.", t0.plusSeconds(30));
        place(43, "In review", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        assertThat(count("issue_hops")).isZero();
    }

    @Test
    void aStrangersCommentDoesNotLetTheAgentsStartAfresh() {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("insert into issue_hops (repo_id, issue_number, hops) values (?, 42, 6)").param(repo).update();

        comment(9001, 42, "drive-by", "NONE", "Keep going!", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));

        assertThat(count("issue_hops")).isEqualTo(1);
    }

    @Test
    void aMoveGitHubRefusesIsSaidInTheTrailAndTheRunStillStands() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        GITHUB.respondToBody("POST", "/graphql", "updateProjectV2ItemFieldValue", 200,
                "{\"data\": {\"updateProjectV2ItemFieldValue\": null}, \"errors\": [{\"type\": \"FORBIDDEN\"}]}");
        endingWith("Status: done");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body())
                .contains("Not moved: GitHub rejected the token")
                .contains("Projects: Read and write under Organization permissions"));
        assertThat(jdbc.sql("select status from run").query(String.class).single()).isEqualTo("succeeded");
        assertThat(jdbc.sql("select column_name from board_item where issue_number = 42").query(String.class).single())
                .isEqualTo("In progress");
        assertThat(count("issue_hops")).isZero();
    }

    @Test
    void aRuleForAColumnTheBoardNoLongerHasMovesNothing() throws Exception {
        developerAndReviewer();
        place(42, "In progress", t0.minusHours(1));
        clock.tick(t0);
        jdbc.sql("update agent_rule set column_name = 'Gone' where status = 'done'").update();
        endingWith("Status: done");

        post("/agents/" + agentId("Developer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body())
                .contains("Not moved: the board has no column called Gone."));
    }

    @Test
    void aMoveToAColumnNobodyWorksOnSaysSo() throws Exception {
        developerAndReviewer();
        place(42, "In review", t0.minusHours(1));
        clock.tick(t0);
        endingWith("Status: approve");

        post("/agents/" + agentId("Reviewer") + "/run", "issue", "#42");
        awaitRuns();

        eventually(() -> assertThat(get(project + "/activity").body()).contains("Moved. No agent works on Done."));
    }

    @Test
    void theActivityOfAnUnknownProjectIsNotFound() {
        assertThat(get("/projects/999/activity").statusCode()).isEqualTo(404);
    }

    // --- Helpers ---

    private void developerAndReviewer() {
        post(agents, "name", "Developer", "skill", "" + skill, "kind", "state", "boardColumn", "In progress",
                "ruleStatus", "done", "ruleColumn", "In review");
        post(agents, "name", "Reviewer", "skill", "" + skill, "kind", "state", "boardColumn", "In review",
                "ruleStatus", "approve", "ruleColumn", "Done", "ruleStatus", "request changes", "ruleColumn", "In progress");
    }

    /** Makes the next agent run end with this closing message. */
    private void endingWith(String result) {
        DOCKER.reset();
        DOCKER.agent("echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"" + result + "\"}'");
    }

    private void agentOn(String name, String column) {
        HttpResponse<String> created = post(agents, "name", name, "skill", "" + skill, "kind", "state", "boardColumn", column);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
    }

    private void eagerAgentOn(String name, String column) {
        HttpResponse<String> created = post(agents, "name", name, "skill", "" + skill, "kind", "state",
                "boardColumn", column, "eager", "true");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
    }

    private void rememberingAgentOn(String name, String column) {
        HttpResponse<String> created = post(agents, "name", name, "skill", "" + skill, "kind", "state",
                "boardColumn", column, "eager", "true", "remembers", "true");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
    }

    /**
     * An agent that counts its turns, keeps each prompt, says how it was started, and asks a question.
     * Like the real CLI, a continued conversation keeps its name.
     *
     * @param first shell to run before anything else in each turn
     */
    private void talkingAgent(String first) {
        DOCKER.reset();
        DOCKER.agent("n=$(($(cat \"$D/turns\" 2>/dev/null || echo 0) + 1)); echo $n > \"$D/turns\"\n"
                + "cp \"$INPUT/prompt.md\" \"$D/prompt-$n.md\"\n"
                + "echo \"resume=$GESCHAEFTSFUEHRER_RESUME sessions=$SESSIONS\" >> \"$D/turn-log\"\n"
                + first + "\n"
                + "echo '{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"'${GESCHAEFTSFUEHRER_RESUME:-00000000-0000-4000-8000-00000000000$n}'\"}'\n"
                + "echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"Thinking.\"}]}}'\n"
                + "echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"Status: needs answer\\\\nQuestion '$n'\"}'");
    }

    /** A remembering agent on Ready answers a first comment on issue 42. Answers that run. */
    private long firstTurnOfAConversation() throws InterruptedException {
        place(42, "Ready", t0.minusHours(1));
        rememberingAgentOn("Grill", "Ready");
        if (!DOCKER.exists("agent.sh")) {
            talkingAgent("");
        }
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "Make it blue.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();
        assertThat(count("session")).isEqualTo(1);
        return jdbc.sql("select max(id) from run").query(Long.class).single();
    }

    /** Where the one conversation there is keeps its files. */
    private String sessionDirectory() {
        return DATA_DIR.resolve("sessions").resolve(jdbc.sql("select id from session").query(Long.class).single().toString())
                .toAbsolutePath().toString();
    }

    /** An agent that does not wait is woken by a comment on issue 42 and ends with this closing message. */
    private void answeringAComment(String result, int reactionAnswer) throws InterruptedException {
        place(42, "Ready", t0.minusHours(1));
        eagerAgentOn("Developer", "Ready");
        endingWith(result);
        GITHUB.respond("POST", REPO + "/issues/comments/9001/reactions", reactionAnswer, Map.of(), "{\"id\": 1}");
        clock.tick(t0);
        comment(9001, 42, "octocat", "OWNER", "Rename the button to Save.", t0.plusSeconds(30));
        clock.tick(t0.plusMinutes(1));
        awaitRuns();
    }

    /** Every reaction Geschäftsführer asked GitHub for, as "path body", in order. */
    private List<String> reactions() {
        return GITHUB.requests().stream().filter(request -> request.path().endsWith("/reactions"))
                .map(request -> request.path() + " " + request.body()).toList();
    }

    /** Who is where in this project's office, as the page is told. */
    private String office() {
        return get(project + "/office/figures").body();
    }

    /** The part of the office's answer that is about one agent. */
    private String figure(String name) {
        String all = office();
        int from = all.indexOf("{\"agentId\":" + agentId(name) + ",");
        assertThat(from).as(all).isNotNegative();
        return all.substring(from, all.indexOf('}', from) + 1);
    }

    /** A Developer that picks issues up from Ready, works on them in In progress and hands them to In review. */
    private void developerPickingUpFromReady(String remembers) {
        HttpResponse<String> created = post(agents, "name", "Developer", "skill", "" + skill, "kind", "state",
                "boardColumn", "Ready", "workingColumn", "In progress", "eager", "true",
                "remembers", "" + !remembers.isEmpty(), "ruleStatus", "done", "ruleColumn", "In review");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
    }

    /** A scheduled agent is run by hand and raises one issue; GitHub answers the request to add it as given. */
    private long aJobThatRaisesOneIssue(String answerToAdding) throws InterruptedException {
        GITHUB.respond(REPO + "/issues", 200, Map.of(), "[]");
        GITHUB.respond("POST", REPO + "/issues", 201, Map.of(),
                "{\"html_url\": \"https://github.com/octocat/Hello-World/issues/50\", \"node_id\": \"I_new\"}");
        GITHUB.respondToBody("POST", "/graphql", "addProjectV2ItemById", 200, answerToAdding);
        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "cron", "@daily",
                "repo", "" + jdbc.sql("select id from repo").query(Long.class).single());
        DOCKER.reset();
        DOCKER.agent("printf '# Upload accepts scripts\\nAn SVG can carry one.\\n' > \"$ISSUES/01.md\";"
                + " echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"Raised one.\"}'");
        GITHUB.requests().clear();

        post("/agents/" + agentId("Sweep") + "/run");
        awaitRuns();
        return jdbc.sql("select max(id) from run").query(Long.class).single();
    }

    private long agentId(String name) {
        return jdbc.sql("select id from agent where name = ?").param(name).query(Long.class).single();
    }

    /** Puts an issue in a column of the stubbed board, as if a person had dragged it there. */
    private void place(int issue, String column, ZonedDateTime when) {
        onBoard.put(issue, column);
        since.put(issue, when);
        showBoard();
    }

    private void showBoard() {
        StringBuilder items = new StringBuilder();
        onBoard.forEach((issue, column) -> items.append(items.isEmpty() ? "" : ",")
                .append("{\"id\": \"item-").append(issue).append("\", \"content\": {\"__typename\": \"Issue\", \"number\": ")
                .append(issue).append(", \"repository\": {\"nameWithOwner\": \"octocat/Hello-World\"}},")
                .append(" \"fieldValueByName\": {\"name\": \"").append(column).append("\", \"updatedAt\": \"")
                .append(since.get(issue).toInstant()).append("\"}}"));
        GITHUB.respond("POST", "/graphql", 200, Map.of(), "{\"data\": {\"organization\": {\"projectV2\": {"
                + "\"id\": \"PVT_board7\", \"field\": {\"id\": \"PVTSSF_status\", \"options\": ["
                + "{\"id\": \"opt_backlog\", \"name\": \"Backlog\"}, {\"id\": \"opt_ready\", \"name\": \"Ready\"},"
                + "{\"id\": \"opt_in_progress\", \"name\": \"In progress\"}, {\"id\": \"opt_in_review\", \"name\": \"In review\"},"
                + "{\"id\": \"opt_done\", \"name\": \"Done\"}]},"
                + "\"items\": {\"pageInfo\": {\"hasNextPage\": false, \"endCursor\": null}, \"nodes\": [" + items + "]}}}}}");
    }

    /** Adds a comment to what the stubbed repo answers with. */
    private void comment(long id, int issue, String author, String association, String body, ZonedDateTime when) {
        comments.add("{\"id\": " + id + ", \"issue_url\": \"https://api.github.com/repos/octocat/Hello-World/issues/" + issue
                + "\", \"author_association\": \"" + association + "\", \"created_at\": \"" + when.toInstant()
                + "\", \"body\": \"" + body + "\", \"user\": {\"login\": \"" + author + "\"}}");
        GITHUB.respond(REPO + "/issues/comments", 200, Map.of(), "[" + String.join(",", comments) + "]");
        // A run reads the same comments on the issue itself.
        GITHUB.respond(REPO + "/issues/" + issue + "/comments", 200, Map.of(), "["
                + String.join(",", comments.stream().filter(one -> one.contains("/issues/" + issue + "\"")).toList()) + "]");
    }
}
