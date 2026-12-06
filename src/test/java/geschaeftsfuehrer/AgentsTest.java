package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.ZonedDateTime;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.agent.AgentSchedule;
import geschaeftsfuehrer.agent.AgentStarter;
import geschaeftsfuehrer.agent.AgentStore;
import geschaeftsfuehrer.run.TestGit;

/** Agents over real HTTP, with time moved by hand through the agent clock. */
class AgentsTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String BOARD_URL = "https://github.com/orgs/acme/projects/7";
    static final String BOARD = "{\"data\": {\"organization\": {\"projectV2\": {\"field\": {\"options\": ["
            + "{\"name\": \"Todo\"}, {\"name\": \"Ready for review\"}]}}}}}";
    static final String UNTIL_RELEASED = "while [ ! -f \"$D/go\" ] && [ ! -f \"$D/stop-requested\" ]; do sleep 0.02; done";
    static final String MONDAYS = "0 6 * * 1";

    @Autowired
    AgentClock clock;

    String project;
    String agents;
    long skill;
    long repo;
    /** The first Monday 06:00 after the agents in a test were created. */
    ZonedDateTime monday;

    @BeforeEach
    void projectWithASkill() {
        GITHUB.respond(REPO + "/issues", 200, Map.of(), "[]");
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[]");
        GITHUB.respondWithFixture(REPO + "/issues/42", "issue-found.json");
        GITHUB.respondWithFixture(REPO + "/issues/42/comments", "comments.json");
        GITHUB.respond("POST", REPO + "/issues/42/comments", 201, Map.of(), "{\"html_url\": \"https://github.com/c\"}");
        GITHUB.respond("POST", "/graphql", 200, Map.of(), BOARD);
        TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer");
        DOCKER.stream("stream-success.jsonl");
        project = post("/projects", "repo", "octocat/Hello-World").uri().getPath();
        agents = project + "/agents";
        post("/skills", "name", "security-sweep", "description", "Finds holes.", "instructions", "Look for holes.", "model", "haiku");
        skill = jdbc.sql("select id from skill").query(Long.class).single();
        repo = jdbc.sql("select id from repo").query(Long.class).single();
        monday = AgentSchedule.next(AgentSchedule.parse(MONDAYS).orElseThrow(), ZonedDateTime.now().plusMinutes(1), 1).get(0);
    }

    // --- Setting agents up ---

    @Test
    void aProjectStartsWithoutAgentsAndLinksToThem() {
        assertThat(get(project).body()).contains("href=\"" + agents + "\"");
        assertThat(get(agents).body()).contains("No agents yet.").contains("New agent").contains(">security-sweep</option>")
                .contains(">octocat/Hello-World</option>");
    }

    @Test
    void aScheduledAgentIsListedWithItsSkillScheduleAndNextRun() {
        HttpResponse<String> created = createSweep("Monday sweep", MONDAYS);

        assertThat(created.statusCode()).isEqualTo(200);
        assertThat(created.uri().getPath()).isEqualTo(agents);
        assertThat(created.body())
                .contains(">Monday sweep<")
                .contains(">security-sweep<")
                .contains("0 6 * * 1 on octocat/Hello-World")
                .contains("Next: " + AgentSchedule.inWords(monday))
                .contains(">Switch off<")
                .doesNotContain("No agents yet.");
    }

    @Test
    void aBranchIsShownWhenTheAgentHasOne() {
        post(agents, "name", "Release sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo,
                "branch", "release/1.2", "cron", "@daily");

        assertThat(get(agents).body()).contains("@daily on octocat/Hello-World@release/1.2");
    }

    @Test
    void aRejectedAgentKeepsWhatWasTypedAndShowsWhenItsScheduleWouldComeRound() {
        HttpResponse<String> rejected = post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule",
                "repo", "" + repo, "branch", "a..b", "cron", MONDAYS, "instructions", "Only payments.", "model", "opus");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body())
                .contains("That does not look like a branch name.")
                .contains("value=\"Sweep\"").contains("value=\"a..b\"").contains("value=\"0 6 * * 1\"")
                .contains("value=\"opus\"").contains("Only payments.")
                .contains("Comes round next:").contains(AgentSchedule.inWords(monday));
        assertThat(count("agent")).isZero();
    }

    @Test
    void aBadScheduleIsRejectedWithAnExample() {
        HttpResponse<String> rejected = createSweep("Sweep", "every monday");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(rejected.body()).contains("five cron fields, such as 0 6 * * 1").doesNotContain("Comes round next:");
    }

    @Test
    void anAgentsNameIsUniqueWithinItsProject() {
        createSweep("Sweep", MONDAYS);

        HttpResponse<String> again = createSweep("Sweep", "@daily");

        assertThat(again.statusCode()).isEqualTo(422);
        assertThat(again.body()).contains("already has an agent called");
        assertThat(count("agent")).isEqualTo(1);
    }

    @Test
    void anAgentCanBeEditedAndRenamedButNotToATakenName() {
        createSweep("Sweep", MONDAYS);
        createSweep("Other", MONDAYS);
        long agent = agentId("Sweep");
        assertThat(get("/agents/" + agent).body()).contains("Edit agent").contains("value=\"Sweep\"")
                .contains("action=\"/agents/" + agent + "\"").contains("Delete");

        HttpResponse<String> saved = post("/agents/" + agent, "name", "Daily sweep", "skill", "" + skill,
                "kind", "schedule", "repo", "" + repo, "cron", "@daily", "instructions", "Only payments.");
        HttpResponse<String> taken = post("/agents/" + agent, "name", "Other", "skill", "" + skill,
                "kind", "schedule", "repo", "" + repo, "cron", "@daily");

        assertThat(saved.uri().getPath()).isEqualTo(agents);
        assertThat(saved.body()).contains(">Daily sweep<").contains("@daily on octocat/Hello-World").doesNotContain(">Sweep<");
        assertThat(get("/agents/" + agent).body()).contains("Only payments.");
        assertThat(taken.statusCode()).isEqualTo(422);
        assertThat(taken.body()).contains("already has an agent called").contains("action=\"/agents/" + agent + "\"");
    }

    @Test
    void aBadEditIsRejectedAndChangesNothing() {
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");

        HttpResponse<String> rejected = post("/agents/" + agent, "name", "", "skill", "" + skill, "kind", "schedule",
                "repo", "" + repo, "cron", "@daily");

        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(jdbc.sql("select name || '|' || cron from agent").query(String.class).single()).isEqualTo("Sweep|0 6 * * 1");
    }

    @Test
    void aSkillOrRepoThatIsNotAChoiceIsRejected() {
        assertThat(post(agents, "name", "A", "skill", "999", "kind", "schedule", "repo", "" + repo, "cron", "@daily").body())
                .contains("Choose a skill.");
        assertThat(post(agents, "name", "A", "skill", "not-a-number", "kind", "schedule", "repo", "999", "cron", "@daily").body())
                .contains("Choose a skill.").contains("Choose one of this project&#39;s repos.");
        assertThat(count("agent")).isZero();
    }

    @Test
    void deletingAnAgentKeepsItsRunsAndTheirRecordOfWhoStartedThem() throws Exception {
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");
        long run = runNow(agent);
        awaitRuns();

        HttpResponse<String> deleted = post("/agents/" + agent + "/delete");

        assertThat(deleted.uri().getPath()).isEqualTo(agents);
        assertThat(deleted.body()).contains("No agents yet.");
        assertThat(get("/runs/" + run).body()).contains("Sweep (manual)");
    }

    @Test
    void aSkillInUseByAnAgentCannotBeDeleted() {
        createSweep("Sweep", MONDAYS);

        HttpResponse<String> refused = post("/skills/" + skill + "/delete");

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("used by the agent(s) Sweep");
        assertThat(count("skill")).isEqualTo(1);
    }

    @Test
    void unknownAgentsAndProjectsAreNotFound() {
        assertThat(get("/projects/999/agents").statusCode()).isEqualTo(404);
        assertThat(post("/projects/999/agents", "name", "x").statusCode()).isEqualTo(404);
        assertThat(get("/agents/999").statusCode()).isEqualTo(404);
        assertThat(post("/agents/999", "name", "x").statusCode()).isEqualTo(404);
        assertThat(post("/agents/999/delete").statusCode()).isEqualTo(404);
        assertThat(post("/agents/999/enabled", "enabled", "false").statusCode()).isEqualTo(404);
        assertThat(post("/agents/999/run").statusCode()).isEqualTo(404);
    }

    // --- Run now ---

    @Test
    void runNowStartsTheAgentsJobWithItsModelAndExtraInstructions() throws Exception {
        post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", MONDAYS,
                "instructions", "Only look at the payments module.", "model", "opus");
        long agent = agentId("Sweep");

        long run = runNow(agent);
        awaitRuns();

        assertThat(get("/runs/" + run).body())
                .contains("Succeeded").contains("octocat/Hello-World@master").contains("Sweep (manual)")
                .containsSubsequence("<dt>Model</dt>", "opus");
        assertThat(String.join("\n", DOCKER.calls())).contains("--env ANTHROPIC_MODEL=opus");
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + run + "/input/prompt.md")))
                .startsWith("/security-sweep\n")
                .containsSubsequence("## Extra instructions for this run", "Only look at the payments module.");
        assertThat(get(agents).body()).contains("href=\"/runs/" + run + "\"").contains("run-succeeded");
    }

    @Test
    void withoutItsOwnModelAnAgentUsesItsSkills() throws Exception {
        createSweep("Sweep", MONDAYS);

        runNow(agentId("Sweep"));
        awaitRuns();

        assertThat(String.join("\n", DOCKER.calls())).contains("--env ANTHROPIC_MODEL=haiku");
    }

    @Test
    void anAgentOnItsOwnBranchRunsThere() throws Exception {
        TestGit.git(GIT_REMOTE, "branch", "geschaeftsfuehrer-test/release", "master");
        try {
            post(agents, "name", "Sweep", "skill", "" + skill, "kind", "schedule", "repo", "" + repo,
                    "branch", "geschaeftsfuehrer-test/release", "cron", MONDAYS);

            long run = runNow(agentId("Sweep"));
            awaitRuns();

            assertThat(get("/runs/" + run).body()).contains("octocat/Hello-World@geschaeftsfuehrer-test/release");
        } finally {
            TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer-test");
        }
    }

    @Test
    void runNowSaysWhyItCouldNotStart() {
        createSweep("Sweep", MONDAYS);
        GITHUB.respond(REPO, 502, Map.of(), "{}");

        HttpResponse<String> refused = post("/agents/" + agentId("Sweep") + "/run");

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("Could not read octocat/Hello-World. Could not reach GitHub.").contains(">Sweep<");
        assertThat(count("run")).isZero();
    }

    // --- The clock ---

    @Test
    void anAgentRunsWhenItsTimeComesAndNotBefore() throws Exception {
        createSweep("Sweep", MONDAYS);

        clock.tick(monday.minusMinutes(1));
        assertThat(count("run")).isZero();

        clock.tick(monday);
        awaitRuns();

        assertThat(jdbc.sql("select trigger || '|' || agent_name || '|' || target_branch || '|' || status from run")
                .query(String.class).single()).isEqualTo("schedule|Sweep|master|succeeded");
        assertThat(get("/runs/" + onlyRun()).body()).contains("Sweep (schedule)");
    }

    @Test
    void aMomentIsOnlyRunOnce() throws Exception {
        createSweep("Sweep", MONDAYS);

        clock.tick(monday);
        awaitRuns();
        clock.tick(monday.plusMinutes(1));
        clock.tick(monday.plusDays(3));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void aMissedMomentIsMadeUpForOnceIfItIsRecent() throws Exception {
        createSweep("Hourly", "@hourly");

        clock.tick(monday.plusHours(20));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void aMomentMissedLongAgoIsLetGoAndTheNextOneStillRuns() throws Exception {
        createSweep("Sweep", MONDAYS);

        clock.tick(monday.plusHours(25));
        assertThat(count("run")).isZero();

        clock.tick(monday.plusWeeks(1));
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void anAgentThatIsSwitchedOffDoesNotRunAndOwesNothingWhenSwitchedBackOn() throws Exception {
        createSweep("Sweep", "@hourly");
        long agent = agentId("Sweep");

        HttpResponse<String> off = post("/agents/" + agent + "/enabled", "enabled", "false");
        clock.tick(monday);

        assertThat(off.body()).contains("Switched off.").contains(">Switch on<");
        assertThat(count("run")).isZero();

        post("/agents/" + agent + "/enabled", "enabled", "true");
        clock.tick(ZonedDateTime.now());

        assertThat(count("run")).isZero();
        assertThat(get(agents).body()).contains("Next: ").contains(">Switch off<");
    }

    @Test
    void anAgentStillBusyWithItsLastRunSkipsItsNextTurn() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("Hourly", "@hourly");

        clock.tick(monday);
        eventually(() -> assertThat(count("run")).isEqualTo(1));
        clock.tick(monday.plusHours(1));
        clock.tick(monday.plusHours(1).plusMinutes(1));

        assertThat(count("run")).isEqualTo(1);
        DOCKER.flag("go");
        awaitRuns();
    }

    @Test
    void onlyTwoRunsGoAtOnceAndTheRestWaitTheirTurn() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("A", MONDAYS);
        createSweep("B", MONDAYS);
        createSweep("C", MONDAYS);

        clock.tick(monday);

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(2));
        assertThat(count("run")).isEqualTo(2);
        assertThat(get(agents).body()).containsOnlyOnce("Waiting for a free slot.");

        clock.tick(monday.plusMinutes(1));
        assertThat(count("run")).isEqualTo(2);

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(monday.plusMinutes(2));
        awaitRuns();

        assertThat(jdbc.sql("select agent_name from run order by id").query(String.class).list()).containsExactly("A", "B", "C");
        assertThat(get(agents).body()).doesNotContain("Waiting for a free slot.");
    }

    @Test
    void aProjectsOwnCapHoldsItsAgentsBackBelowTheOverallCap() throws Exception {
        post(project + "/runs-at-once", "runs", "1");
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("A", MONDAYS);
        createSweep("B", MONDAYS);

        clock.tick(monday);

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(1));
        assertThat(get(agents).body()).containsOnlyOnce("Waiting for a free slot.");
        clock.tick(monday.plusMinutes(1));
        assertThat(count("run")).isEqualTo(1);

        DOCKER.flag("go");
        awaitRuns();
        clock.tick(monday.plusMinutes(2));
        awaitRuns();
        assertThat(jdbc.sql("select agent_name from run order by id").query(String.class).list()).containsExactly("A", "B");
    }

    @Test
    void aFullProjectDoesNotHoldBackAnAgentOfAnotherProject() throws Exception {
        post(project + "/runs-at-once", "runs", "1");
        jdbc.sql("insert into project (name) values ('Other')").update();
        long other = jdbc.sql("select id from project where name = 'Other'").query(Long.class).single();
        jdbc.sql("insert into project_repo (project_id, repo_id) values (?, ?)").params(other, repo).update();
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("A", MONDAYS);
        createSweep("B", MONDAYS);
        post("/projects/" + other + "/agents", "name", "X", "skill", "" + skill, "kind", "schedule", "repo", "" + repo,
                "cron", MONDAYS);

        clock.tick(monday);

        eventually(() -> assertThat(jdbc.sql("select agent_name from run where status = 'running' order by id")
                .query(String.class).list()).containsExactly("A", "X"));
        DOCKER.flag("go");
        awaitRuns();
        clock.tick(monday.plusMinutes(1));
        awaitRuns();
        assertThat(count("run")).isEqualTo(3);
    }

    @Test
    void runNowIgnoresTheCap() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("A", MONDAYS);
        createSweep("B", MONDAYS);
        createSweep("C", MONDAYS);
        clock.tick(monday);
        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(2));

        runNow(agentId("C"));

        eventually(() -> assertThat(count("run where status = 'running'")).isEqualTo(3));
        DOCKER.flag("go");
        awaitRuns();
    }

    @Test
    void anAgentSwitchesItselfOffAfterThreeFailuresInARowAndSaysWhy() throws Exception {
        DOCKER.stream("stream-auth-failed.jsonl");
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");

        for (int week = 0; week < 2; week++) {
            clock.tick(monday.plusWeeks(week));
            awaitRuns();
        }
        eventually(() -> assertThat(failures(agent)).isEqualTo(2));
        assertThat(get(agents).body()).contains(">Switch off<").doesNotContain("Switched off after");

        clock.tick(monday.plusWeeks(2));
        awaitRuns();

        eventually(() -> assertThat(get(agents).body())
                .contains("Switched off after 3 failures in a row. The last one: The agent reported an error: Failed to authenticate")
                .contains(">Switch on<"));
        clock.tick(monday.plusWeeks(3));
        assertThat(count("run")).isEqualTo(3);
    }

    @Test
    void switchingAnAgentBackOnForgivesItsFailures() throws Exception {
        DOCKER.stream("stream-auth-failed.jsonl");
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");
        for (int week = 0; week < 3; week++) {
            clock.tick(monday.plusWeeks(week));
            awaitRuns();
        }
        eventually(() -> assertThat(failures(agent)).isEqualTo(3));

        post("/agents/" + agent + "/enabled", "enabled", "true");

        assertThat(failures(agent)).isZero();
        assertThat(get(agents).body()).doesNotContain("Switched off after").contains(">Switch off<");
    }

    @Test
    void aSuccessWipesTheSlate() throws Exception {
        DOCKER.stream("stream-auth-failed.jsonl");
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");
        for (int week = 0; week < 2; week++) {
            clock.tick(monday.plusWeeks(week));
            awaitRuns();
        }
        eventually(() -> assertThat(failures(agent)).isEqualTo(2));
        DOCKER.stream("stream-success.jsonl");

        runNow(agent);
        awaitRuns();

        eventually(() -> assertThat(failures(agent)).isZero());
    }

    @Test
    void beingStoppedByHandDoesNotCountAgainstAnAgent() throws Exception {
        DOCKER.agent(UNTIL_RELEASED);
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");

        long run = runNow(agent);
        post("/runs/" + run + "/stop");
        awaitRuns();

        assertThat(get("/runs/" + run).body()).contains("Stopped");
        Thread.sleep(200);
        assertThat(failures(agent)).isZero();
    }

    @Test
    void anAgentThatCannotEvenStartCountsAsAFailure() throws Exception {
        createSweep("Sweep", MONDAYS);
        long agent = agentId("Sweep");
        GITHUB.respond(REPO, 502, Map.of(), "{}");

        clock.tick(monday);

        assertThat(failures(agent)).isEqualTo(1);
        assertThat(count("run")).isZero();
    }

    @Test
    void anAgentCanBeGivenTheAppsEnvironment() {
        post(agents, "name", "Barmen", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", MONDAYS,
                "appEnvironment", "true");

        assertThat(jdbc.sql("select app_environment from agent where name = 'Barmen'").query(Boolean.class).single()).isTrue();
        assertThat(get("/agents/" + agentId("Barmen")).body())
                .containsPattern("<input type=\"checkbox\" name=\"appEnvironment\" value=\"true\" checked=\"checked\">\\s*Give its runs the app's environment");
    }

    @Test
    void whileARunHasAPhoneYouCanWatchItsScreenAndTheOfficeShowsIt() throws Exception {
        androidBranch("with-android");
        DOCKER.agent("echo '{\"type\":\"system\",\"subtype\":\"init\",\"model\":\"m\",\"claude_code_version\":\"v\"}';"
                + " while [ ! -f \"$D/stop-requested\" ]; do sleep 0.02; done; exit 143");
        post(agents, "name", "Barmen", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", MONDAYS,
                "branch", "with-android", "appEnvironment", "true");
        long run = runNow(agentId("Barmen"));
        eventually(() -> assertThat(DOCKER.calls()).anyMatch(call -> call.startsWith("run --rm --name geschaeftsfuehrer-run-" + run)));

        HttpResponse<byte[]> screen = http.send(request("/runs/" + run + "/phone.png").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(screen.statusCode()).isEqualTo(200);
        assertThat(screen.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(new String(screen.body())).isEqualTo("PNG-OF-THE-SCREEN");
        assertThat(DOCKER.calls()).contains("exec geschaeftsfuehrer-run-" + run + "-phone /system/bin/screencap -p");
        assertThat(get("/runs/" + run).body()).contains("hx-get=\"/runs/" + run + "/phone\"").contains("hx-trigger=\"every 2s\"");
        assertThat(get("/runs/" + run + "/phone").body()).contains("<img").contains("src=\"/runs/" + run + "/phone.png?at=");
        assertThat(get(project + "/office/figures").body()).contains("\"phone\":true").contains("\"database\":false");

        post("/runs/" + run + "/stop");
        awaitRuns();

        assertThat(get("/runs/" + run + "/phone.png").statusCode()).isEqualTo(404);
        assertThat(get("/runs/" + run).body()).doesNotContain("/phone\"");
    }

    @Test
    void aRunWithoutAPhoneHasNothingToWatch() throws Exception {
        long run = runNow(createdSweep());
        awaitRuns();

        assertThat(get("/runs/" + run + "/phone.png").statusCode()).isEqualTo(404);
        assertThat(get("/runs/" + run).body()).doesNotContain("/phone\"");
    }

    private long createdSweep() {
        createSweep("Sweep", MONDAYS);
        return agentId("Sweep");
    }

    @Test
    void anEnvironmentThatWillNotStartIsNotHeldAgainstTheAgent() throws Exception {
        androidBranch("with-android");
        DOCKER.flag("phone-fails");
        post(agents, "name", "Barmen", "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", MONDAYS,
                "branch", "with-android", "appEnvironment", "true");
        long agent = agentId("Barmen");

        long run = runNow(agent);
        awaitRuns();

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("The phone could not be started");
        Thread.sleep(200);
        assertThat(failures(agent)).isZero();
    }

    @Test
    void runsStartedByHandFromTheProjectPageTouchNoAgent() throws Exception {
        createSweep("Sweep", MONDAYS);
        DOCKER.stream("stream-auth-failed.jsonl");

        post(project + "/runs", "skill", "" + skill);
        awaitRuns();

        Thread.sleep(200);
        assertThat(failures(agentId("Sweep"))).isZero();
        assertThat(get("/runs/" + onlyRun()).body()).containsSubsequence("<dt>Started by</dt>", "manual").doesNotContain("Sweep (");
    }

    /** A clock the test sets by hand. */
    static final class HandClock extends java.time.Clock {

        java.time.Instant now;

        HandClock(java.time.Instant now) {
            this.now = now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneId.systemDefault();
        }

        @Override
        public java.time.Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public java.time.Instant instant() {
            return now;
        }
    }

    @Autowired
    geschaeftsfuehrer.run.RunLimits limits;
    @Autowired
    geschaeftsfuehrer.run.SessionStore sessionStore;
    @Autowired
    AgentStore agentStore;
    @Autowired
    geschaeftsfuehrer.run.RunStore runStore;
    @Autowired
    AgentStarter agentStarter;

    @Test
    void theClockHoldsOffJustAfterStartUpAndThenMakesUpForWhatWasMissed() throws Exception {
        createSweep("Sweep", MONDAYS);
        HandClock time = new HandClock(monday.minusMinutes(1).toInstant());
        AgentClock justStarted = new AgentClock(agentStore, runStore, agentStarter, watcher, sessionStore, time, limits,
                java.time.Duration.ofHours(24), java.time.Duration.ofMinutes(2), true);

        time.now = monday.toInstant();
        justStarted.everyMinute();
        assertThat(count("run")).isZero();

        time.now = monday.plusMinutes(1).toInstant();
        justStarted.everyMinute();
        awaitRuns();

        assertThat(count("run")).isEqualTo(1);
    }

    @Test
    void aClockThatIsSwitchedOffNeverStartsAnything() {
        createSweep("Sweep", MONDAYS);
        HandClock time = new HandClock(monday.plusMinutes(5).toInstant());
        AgentClock off = new AgentClock(agentStore, runStore, agentStarter, watcher, sessionStore, time, limits,
                java.time.Duration.ofHours(24), java.time.Duration.ZERO, false);

        off.everyMinute();

        assertThat(count("run")).isZero();
    }

    // --- The board, and agents on its columns ---

    @Test
    void connectingABoardChecksItCanBeReadAndStoresItsAddress() {
        HttpResponse<String> connected = post(project + "/board", "board", " github.com/orgs/acme/projects/7/views/1 ");

        assertThat(connected.statusCode()).isEqualTo(200);
        assertThat(connected.uri().getPath()).isEqualTo(project + "/settings");
        assertThat(connected.body()).contains("value=\"" + BOARD_URL + "\"");
        assertThat(GITHUB.requests()).anyMatch(request -> request.path().equals("/graphql")
                && request.body().contains("\"owner\":\"acme\"") && request.body().contains("\"number\":7"));
    }

    @Test
    void aBoardThatCannotBeReadIsNotConnectedAndThePermissionIsNamed() {
        GITHUB.respond("POST", "/graphql", 200, Map.of(), "{\"data\": {\"organization\": null}, \"errors\": [{}]}");

        HttpResponse<String> refused = post(project + "/board", "board", BOARD_URL);

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body())
                .contains("Could not read the board. GitHub says not found, or the token has no access to it.")
                .contains("Projects: Read-only under Organization permissions")
                .contains("value=\"" + BOARD_URL + "\"");
        assertThat(jdbc.sql("select board_url from project").query(String.class).optional()).isEmpty();
    }

    @Test
    void somethingThatIsNotABoardIsRejectedWithoutCallingGitHub() {
        GITHUB.requests().clear();

        HttpResponse<String> refused = post(project + "/board", "board", "https://github.com/octocat/Hello-World");

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("Paste the board&#39;s address");
        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void anEmptyBoardAddressDisconnectsIt() {
        post(project + "/board", "board", BOARD_URL);

        post(project + "/board", "board", "  ");

        assertThat(jdbc.sql("select board_url from project").query(String.class).optional()).isEmpty();
        assertThat(post("/projects/999/board", "board", BOARD_URL).statusCode()).isEqualTo(404);
    }

    @Test
    void withoutABoardAStateAgentCannotBeCreated() {
        assertThat(get(agents).body()).contains("Connect a board on the project page first.");

        HttpResponse<String> refused = post(agents, "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Todo");

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("Connect a board on the project page first.");
    }

    @Test
    void aStateAgentChoosesOneOfTheBoardsRealColumnsAndSaysItIsWatching() {
        post(project + "/board", "board", BOARD_URL);
        assertThat(get(agents).body()).contains(">Todo</option>").contains(">Ready for review</option>");

        HttpResponse<String> typo = post(agents, "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "To do");
        HttpResponse<String> created = post(agents, "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready for review");

        assertThat(typo.statusCode()).isEqualTo(422);
        assertThat(typo.body()).contains("Choose one of the board&#39;s columns.");
        assertThat(created.body())
                .contains(">Triage<")
                .contains("issues in &quot;Ready for review&quot;")
                .contains("Watching the board.")
                .contains("placeholder=\"GitHub issue URL\"");
        assertThat(get("/agents/" + agentId("Triage")).body()).containsPattern("value=\"Ready for review\"[^>]*selected");
    }

    @Test
    void aBoardThatHasBecomeUnreadableIsSaidOnTheAgentForm() {
        post(project + "/board", "board", BOARD_URL);
        GITHUB.respond("POST", "/graphql", 502, Map.of(), "{}");

        assertThat(get(agents).body()).contains("Could not read the board. Could not reach GitHub.");
    }

    @Test
    void aStateAgentIsNeverStartedByTheClock() {
        post(project + "/board", "board", BOARD_URL);
        post(agents, "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Todo");

        clock.tick(monday.plusWeeks(2));

        assertThat(count("run")).isZero();
    }

    @Test
    void aStateAgentCanBeRunByHandOnAnIssue() throws Exception {
        post(project + "/board", "board", BOARD_URL);
        post(agents, "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Todo", "instructions", "Be brief.");
        long agent = agentId("Triage");

        HttpResponse<String> started = post("/agents/" + agent + "/run", "issue", "octocat/Hello-World#42");
        awaitRuns();

        assertThat(started.uri().getPath()).matches("/runs/\\d+");
        assertThat(started.body()).contains("octocat/Hello-World#42").contains("Triage (manual)");
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + onlyRun() + "/input/prompt.md")))
                .contains("Be brief.").contains("BEGIN ISSUE");
        HttpResponse<String> refused = post("/agents/" + agent + "/run", "issue", "not an issue");
        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("Enter an issue as its GitHub URL");
    }

    // --- Helpers ---

    private HttpResponse<String> createSweep(String name, String cron) {
        return post(agents, "name", name, "skill", "" + skill, "kind", "schedule", "repo", "" + repo, "cron", cron);
    }

    private long agentId(String name) {
        return jdbc.sql("select id from agent where name = ?").param(name).query(Long.class).single();
    }

    private int failures(long agent) {
        return jdbc.sql("select failures from agent where id = ?").param(agent).query(Integer.class).single();
    }

    private long runNow(long agent) {
        HttpResponse<String> started = post("/agents/" + agent + "/run");
        assertThat(started.uri().getPath()).as(started.body()).matches("/runs/\\d+");
        return Long.parseLong(started.uri().getPath().substring("/runs/".length()));
    }

    private long onlyRun() {
        return jdbc.sql("select id from run").query(Long.class).single();
    }
}
