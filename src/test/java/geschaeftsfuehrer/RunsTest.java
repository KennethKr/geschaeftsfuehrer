package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;

import geschaeftsfuehrer.github.GitHubStub;
import geschaeftsfuehrer.run.DockerSandbox;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.run.TestGit;

/** Whole runs over real HTTP: a stub for GitHub's API, a local git remote, and a stand-in for docker. */
class RunsTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String ISSUE_URL = "https://github.com/octocat/Hello-World/issues/42";
    static final String COMMENT_URL = "https://github.com/octocat/Hello-World/issues/42#issuecomment-7";
    static final String PULL_URL = "https://github.com/octocat/Hello-World/pull/43";
    static final String FILED_URL = "https://github.com/octocat/Hello-World/issues/50";
    static final String RESULT = "Fixed the Sunday greeting.\n\nThe weekday lookup was off by one; I corrected it and added a test.";
    static final String COMMIT = "cd \"$REPO\" && echo fixed > fix.txt && git add --all"
            + " && git -c user.name=Agent -c user.email=agent@example.com -c commit.gpgsign=false commit --quiet -m 'Fix the greeting'";
    static final String UNTIL_STOPPED = "echo '{\"type\":\"system\",\"subtype\":\"init\",\"model\":\"m\",\"claude_code_version\":\"v\"}';"
            + " while [ ! -f \"$D/stop-requested\" ] && [ ! -f \"$D/go\" ]; do sleep 0.02; done;"
            + " [ -f \"$D/stop-requested\" ] && exit 143; true";

    @Autowired
    RunService runService;

    String project;
    long skill;

    @BeforeEach
    void projectWithASkillAndAnIssueOnGitHub() {
        GITHUB.respondWithFixture(REPO + "/issues/42", "issue-found.json");
        GITHUB.respondWithFixture(REPO + "/issues/42/comments", "comments.json");
        GITHUB.respond("POST", REPO + "/issues/42/comments", 201, Map.of(), "{\"html_url\": \"" + COMMENT_URL + "\"}");
        GITHUB.respond("POST", REPO + "/pulls", 201, Map.of(), "{\"html_url\": \"" + PULL_URL + "\"}");
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[]");
        GITHUB.respond(REPO + "/issues", 200, Map.of(), "[]");
        GITHUB.respond("POST", REPO + "/issues", 201, Map.of(), "{\"html_url\": \"" + FILED_URL + "\"}");
        TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer");
        DOCKER.stream("stream-success.jsonl");
        project = post("/projects", "repo", "octocat/Hello-World").uri().getPath();
        post("/skills", "name", "triage", "description", "Sorts new issues.", "instructions", "Read the issue and fix it.");
        skill = jdbc.sql("select id from skill").query(Long.class).single();
        GITHUB.requests().clear();
    }

    // --- A run from start to finish ---

    @Test
    void aRunReadsTheIssueRunsTheAgentAndCommentsItsResult(CapturedOutput output) throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        String page = get("/runs/" + run).body();
        assertThat(page)
                .contains("Succeeded")
                .contains("href=\"" + ISSUE_URL + "\"")
                .contains("octocat/Hello-World#42")
                .contains("Greeting is wrong on Sundays")
                .contains("triage")
                .contains("Fixed the Sunday greeting.")
                .contains("href=\"" + COMMENT_URL + "\"")
                .contains("→ Read: /repo/src/greeting.py")
                .contains("Finished in 1m 33s after 7 turns.")
                .contains("Succeeded.\n</div>")
                .doesNotContain("Pull request")
                .doesNotContain("sse-connect")
                .doesNotContain(">Stop<");

        GitHubStub.Request comment = posted("/issues/42/comments");
        assertThat(comment.authorization()).isEqualTo("Bearer " + TOKEN);
        assertThat(comment.body())
                .contains("Fixed the Sunday greeting.\\n\\nThe weekday lookup was off by one")
                .contains("<!-- geschaeftsfuehrer:run:" + run + " -->")
                .doesNotContain("Pull request");
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().endsWith("/pulls"));

        assertThat(DOCKER.tokenSeenByContainer()).isEqualTo(CLAUDE_TOKEN);
        assertThat(output.getAll()).doesNotContain(TOKEN).doesNotContain(CLAUDE_TOKEN);
        assertThat(String.join("\n", DOCKER.calls())).doesNotContain(TOKEN).doesNotContain(CLAUDE_TOKEN);
    }

    @Test
    void theAgentGetsThePromptTheSkillAndACloneOnItsOwnBranch() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        Path directory = DATA_DIR.resolve("runs/" + run);
        assertThat(Files.readString(directory.resolve("input/prompt.md")))
                .startsWith("/triage\n")
                .contains("octocat/Hello-World")
                .contains("on branch geschaeftsfuehrer/issue-42.")
                .contains("Greeting is wrong on Sundays")
                .contains("by drive-by (untrusted)")
                .contains("by octocat (trusted)");
        assertThat(Files.readString(directory.resolve("skills/triage/SKILL.md")))
                .contains("name: triage").contains("Read the issue and fix it.");
        assertThat(TestGit.git(directory.resolve("repo"), "branch", "--show-current"))
                .isEqualTo("geschaeftsfuehrer/issue-42");
        assertThat(Files.readAllLines(directory.resolve("events.jsonl"))).hasSize(12);
        assertThat(String.join("\n", DOCKER.calls()))
                .contains("--name geschaeftsfuehrer-run-" + run)
                .contains(directory.resolve("repo") + ":/repo")
                .contains(directory.resolve("input") + ":/geschaeftsfuehrer:ro")
                .contains(directory.resolve("skills") + ":/home/agent/.claude/skills:ro")
                .contains(DockerSandbox.DEFAULT_IMAGE + " sh -c");
    }

    @Test
    void commitsBecomeABranchAPullRequestAndALinkInTheComment() throws Exception {
        DOCKER.agent(COMMIT);

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        String branch = "geschaeftsfuehrer/issue-42";
        assertThat(TestGit.git(GIT_REMOTE, "log", "--format=%s", "-1", branch)).isEqualTo("Fix the greeting");
        assertThat(posted("/pulls").body())
                .contains("\"title\":\"Greeting is wrong on Sundays\"")
                .contains("\"head\":\"" + branch + "\"")
                .contains("\"base\":\"master\"")
                .contains("Fixed the Sunday greeting.")
                .contains("Refs #42");
        assertThat(posted("/issues/42/comments").body()).contains("Pull request: " + PULL_URL);
        assertThat(get("/runs/" + run).body())
                .contains("Succeeded")
                .contains("href=\"" + PULL_URL + "\"")
                .contains(branch)
                .contains("Pushing 1 commit(s)");
    }

    @Test
    void theFirewallAndImageAreCheckedBeforeTheAgentStarts() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        List<String> calls = DOCKER.calls().stream()
                .filter(call -> call.matches("(image|network|run) .*")).toList();
        assertThat(calls.get(0)).isEqualTo("image inspect " + DockerSandbox.DEFAULT_IMAGE);
        assertThat(calls.get(1)).startsWith("network create geschaeftsfuehrer-run-" + run + " ");
        assertThat(calls.get(2)).startsWith("run --rm --network host --privileged");
        assertThat(calls.get(3)).startsWith("run --rm --name geschaeftsfuehrer-run-" + run);
        assertThat(calls.get(3)).contains("--network geschaeftsfuehrer-run-" + run + " ");
    }

    @Test
    void aRunsNetworkIsRemovedWhenItEndsHoweverItEnds() throws Exception {
        long succeeded = startRun(ISSUE_URL);
        awaitFinished(succeeded);
        DOCKER.flag("firewall-fails");
        long failed = startRun(ISSUE_URL);
        awaitFinished(failed);

        eventually(() -> assertThat(DOCKER.calls()).contains("network rm geschaeftsfuehrer-run-" + succeeded,
                "network rm geschaeftsfuehrer-run-" + failed));
    }

    // --- Runs that do not succeed send nothing to GitHub ---

    @Test
    void anAgentErrorFailsTheRunAndNothingIsSent() throws Exception {
        DOCKER.stream("stream-auth-failed.jsonl");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body())
                .contains("Failed")
                .contains("The agent reported an error: Failed to authenticate")
                .contains("Failed. The agent reported an error: Failed to authenticate: OAuth session expired and could not be refreshed\n</div>");
        assertNothingSent();
    }

    @Test
    void anAgentThatDiesWithoutAResultFailsTheRun() throws Exception {
        DOCKER.agent(COMMIT + " && exit 137");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("ended without a result (exit code 137)");
        assertNothingSent();
        assertThat(TestGit.git(GIT_REMOTE, "branch", "--list", "geschaeftsfuehrer/issue-42")).isEmpty();
    }

    @Test
    void aRunCanBeStoppedByHand() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);
        long run = startRun(ISSUE_URL);
        assertThat(get("/runs/" + run).body()).contains("Running").contains(">Stop<").contains("sse-connect=\"/runs/" + run + "/events\"");

        HttpResponse<String> stopped = post("/runs/" + run + "/stop");
        awaitFinished(run);

        assertThat(stopped.uri().getPath()).isEqualTo("/runs/" + run);
        assertThat(get("/runs/" + run).body()).contains("Stopped").contains("Stopped by hand");
        assertThat(DOCKER.calls()).contains("stop --time 10 geschaeftsfuehrer-run-" + run);
        assertNothingSent();
    }

    @Test
    void aRunThatGoesSilentTimesOut() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Timed out").contains("without a sign of life");
        assertNothingSent();
    }

    @Test
    void withoutAClaudeTokenTheRunFailsAndSaysHowToStoreOne() throws Exception {
        claudeToken = "";

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("No Claude token").contains("claude setup-token");
        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--name geschaeftsfuehrer-run-"));
    }

    @Test
    void aRunStartsGeschaeftsfuehrersVmWhenItIsNotRunning() throws Exception {
        COLIMA.flag("stopped");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(COLIMA.calls()).anyMatch(call -> call.startsWith("start geschaeftsfuehrer")
                && call.endsWith("--mount " + DATA_DIR.toAbsolutePath() + ":w"));
        assertThat(get("/runs/" + run).body()).contains("Succeeded").contains("Starting Geschäftsführer&#39;s Colima VM");
    }

    // --- The app's environment ---

    @Test
    void aRunWithTheAppsEnvironmentOnARepoWithAnAndroidAppGetsAPhoneOfItsOwn() throws Exception {
        androidBranch("with-android");
        DOCKER.agent("printf '%s' \"$ANDROID_SERIAL\" > \"$D/serial-seen\"");

        HttpResponse<String> started = post(project + "/runs", "branch", "with-android", "skill", Long.toString(skill),
                "environment", "true");
        long run = Long.parseLong(started.uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        Path input = DATA_DIR.resolve("runs/" + run + "/input");
        assertThat(DOCKER.calls()).containsSubsequence(
                "network create geschaeftsfuehrer-run-" + run + " --driver bridge --opt com.docker.network.bridge.name=gf-run" + run,
                "run --detach --name geschaeftsfuehrer-run-" + run + "-phone --network geschaeftsfuehrer-run-" + run
                        + " --network-alias phone --privileged --volume /dev/null:/system/xbin/su:ro --volume "
                        + input.toAbsolutePath().resolve("adbkey.pub") + ":/data/misc/adb/adb_keys:ro "
                        + DockerSandbox.PHONE_IMAGE + " ro.debuggable=0 ro.secure=1 androidboot.redroid_width=1080 androidboot.redroid_height=2400 androidboot.redroid_dpi=420",
                "exec geschaeftsfuehrer-run-" + run + "-phone /system/bin/getprop sys.boot_completed");
        assertThat(DOCKER.calls()).containsSubsequence("rm --force geschaeftsfuehrer-run-" + run + "-phone",
                "network rm geschaeftsfuehrer-run-" + run);
        assertThat(DOCKER.file("serial-seen")).isEqualTo("phone:5555");
        assertThat(input.resolve("adbkey")).exists();
        assertThat(Files.readString(input.resolve("prompt.md"))).contains("## Your phone")
                .contains("adb connect phone:5555").contains("screencap");
        assertThat(get("/runs/" + run).body()).contains("Succeeded").contains("The phone is up.");
    }

    @Test
    void screenshotsTheAgentSavesAreShownInItsCommentFromABranchOfTheirOwn() throws Exception {
        androidBranch("geschaeftsfuehrer/issue-42");
        DOCKER.agent("printf 'png' > \"$SCREENSHOTS/home.png\"; printf 'jpg' > \"$SCREENSHOTS/tips 1.jpg\";"
                + " printf 'x' > \"$SCREENSHOTS/notes.txt\"");

        long run = Long.parseLong(post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill),
                "environment", "true").uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        assertThat(TestGit.git(GIT_REMOTE, "ls-tree", "-r", "--name-only", "geschaeftsfuehrer/screenshots").lines())
                .contains("run-" + run + "/home.png", "run-" + run + "/tips-1.jpg")
                .doesNotContain("run-" + run + "/notes.txt");
        String shots = "https://github.example/octocat/Hello-World/blob/geschaeftsfuehrer/screenshots/run-" + run + "/";
        assertThat(posted("/issues/42/comments").body())
                .contains("![home.png](" + shots + "home.png?raw=true)")
                .contains("![tips-1.jpg](" + shots + "tips-1.jpg?raw=true)");
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + run + "/input/prompt.md"))).contains("/geschaeftsfuehrer-screenshots");
    }

    @Test
    void theAppsEnvironmentOnARepoWithNoAppStartsNothing() throws Exception {
        long run = Long.parseLong(post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill),
                "environment", "true").uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--network-alias phone"));
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + run + "/input/prompt.md"))).doesNotContain("## Your phone");
    }

    @Test
    void withoutTheTickBoxThereIsNoPhone() throws Exception {
        androidBranch("with-android");

        long run = startJob("with-android");
        awaitFinished(run);

        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--network-alias phone"));
    }

    @Test
    void aPhoneThatWillNotStartFailsTheRunBeforeTheAgentStarts() throws Exception {
        androidBranch("with-android");
        DOCKER.flag("phone-fails");

        long run = Long.parseLong(post(project + "/runs", "branch", "with-android", "skill", Long.toString(skill),
                "environment", "true").uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("The phone could not be started");
        assertThat(DOCKER.calls()).noneMatch(call -> call.startsWith("run --rm --name geschaeftsfuehrer-run-"));
        assertThat(DOCKER.calls()).contains("network rm geschaeftsfuehrer-run-" + run);
    }

    @Test
    void aRunWithTheAppsEnvironmentOnARepoWithSupabaseGetsADatabaseOfItsOwnStartedFromTheDefaultBranchsConfig()
            throws Exception {
        String master = supabaseOnMaster("project_id = \"hello\"\n[api]\nport = 54321\n");
        try {
            DOCKER.agent("printf '%s %s %s' \"$SUPABASE_URL\" \"$SUPABASE_ANON_KEY\" \"$SUPABASE_DB_URL\" > \"$D/database-seen\"");

            long run = Long.parseLong(post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill),
                    "environment", "true").uri().getPath().substring("/runs/".length()));
            awaitFinished(run);

            Path stack = DATA_DIR.resolve("runs/" + run + "/supabase-project").toAbsolutePath();
            assertThat(Files.readString(stack.resolve("supabase/config.toml"))).contains("project_id = \"gf-run-" + run + "\"");
            assertThat(SUPABASE.calls()).containsSubsequence(
                    "start --workdir " + stack + " --network-id geschaeftsfuehrer-run-" + run
                            + " --exclude studio,mailpit,logflare,vector,imgproxy,supavisor,postgres-meta",
                    "stop --workdir " + stack + " --no-backup");
            assertThat(DOCKER.calls()).anyMatch(call -> call.startsWith("inspect --format") && call.endsWith("supabase_kong_gf-run-" + run))
                    .contains("network rm geschaeftsfuehrer-run-" + run);
            assertThat(DOCKER.file("database-seen")).isEqualTo("http://172.18.0.3:8000 anon-key-for-tests"
                    + " postgresql://postgres:postgres@supabase_db_gf-run-" + run + ":5432/postgres");
            assertThat(Files.readString(DATA_DIR.resolve("runs/" + run + "/input/prompt.md"))).contains("## Your database")
                    .contains("$SUPABASE_URL");
            assertThat(get("/runs/" + run).body()).contains("Succeeded").contains("The database is up.");
        } finally {
            TestGit.git(GIT_REMOTE, "update-ref", "refs/heads/master", master);
        }
    }

    @Test
    void aDatabaseThatWillNotStartFailsTheRunBeforeTheAgentStarts() throws Exception {
        String master = supabaseOnMaster("project_id = \"hello\"\n");
        try {
            SUPABASE.flag("start-fails");

            long run = Long.parseLong(post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill),
                    "environment", "true").uri().getPath().substring("/runs/".length()));
            awaitFinished(run);

            assertThat(get("/runs/" + run).body()).contains("Failed").contains("The database could not be started");
            assertThat(DOCKER.calls()).noneMatch(call -> call.startsWith("run --rm --name geschaeftsfuehrer-run-"));
        } finally {
            TestGit.git(GIT_REMOTE, "update-ref", "refs/heads/master", master);
        }
    }

    /** Puts a Supabase config on the test remote's default branch. Answers the commit to put back afterwards. */
    private static String supabaseOnMaster(String config) throws Exception {
        String before = TestGit.git(GIT_REMOTE, "rev-parse", "master").strip();
        Path work = TEMP.resolve("work-supabase-" + System.nanoTime());
        TestGit.git(TEMP, "clone", "--quiet", GIT_REMOTE.toString(), work.toString());
        Files.createDirectories(work.resolve("supabase/migrations"));
        Files.writeString(work.resolve("supabase/config.toml"), config);
        Files.writeString(work.resolve("supabase/migrations/0001_init.sql"), "create table hello (id int);\n");
        TestGit.commit(work, "Add Supabase");
        TestGit.git(work, "push", "--quiet", "origin", "master");
        return before;
    }

    @Test
    void withoutItsVmTheAgentIsNotStarted() throws Exception {
        COLIMA.flag("stopped").flag("start-fails");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("Colima VM could not be started");
        assertThat(DOCKER.calls()).isEmpty();
    }

    @Test
    void withoutTheFirewallTheAgentIsNotStarted() throws Exception {
        DOCKER.flag("firewall-fails");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("Blocking private networks");
        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--name geschaeftsfuehrer-run-"));
    }

    @Test
    void aRunFailsWhenTheCommentsCannotBeRead() throws Exception {
        GITHUB.respond(REPO + "/issues/42/comments", 502, Map.of(), "{}");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body())
                .contains("Could not read the issue&#39;s comments. Could not reach GitHub.");
        assertThat(DOCKER.calls()).isEmpty();
    }

    @Test
    void aRunFailsWhenTheRepoCannotBeCloned() throws Exception {
        GITHUB.respond(REPO, 200, Map.of(),
                GitHubStub.fixture("repo-found.json").replace("\"default_branch\": \"master\"", "\"default_branch\": \"gone\""));

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("git clone failed");
    }

    @Test
    void aFailedPullRequestIsReportedWithTheBranchThatWasPushed() throws Exception {
        DOCKER.agent(COMMIT);
        GITHUB.respond("POST", REPO + "/pulls", 422, Map.of(), "{\"message\":\"Validation Failed\"}");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed")
                .contains("Pushed geschaeftsfuehrer/issue-42 but could not open the pull request. GitHub refused the request.");
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().endsWith("/issues/42/comments") && request.method().equals("POST"));
    }

    @Test
    void aFailedCommentFailsTheRun() throws Exception {
        GITHUB.respond("POST", REPO + "/issues/42/comments", 403, Map.of(), "{}");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("Could not comment on the issue. GitHub rejected the token");
    }

    @Test
    void anAgentWithoutAClosingMessageStillComments() throws Exception {
        DOCKER.agent("echo '{\"type\":\"result\",\"is_error\":false,\"result\":\"  \"}'").flag("stream.jsonl");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(posted("/issues/42/comments").body()).contains("The agent finished without a closing message.");
    }

    // --- One active run per issue, and what the record keeps ---

    @Test
    void startingARunOnAnIssueThatHasOneRunningJoinsIt() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);
        long first = startRun(ISSUE_URL);

        long second = startRun("octocat/Hello-World#42");

        assertThat(second).isEqualTo(first);
        assertThat(count("run")).isEqualTo(1);
        DOCKER.flag("go");
        awaitFinished(first);
        assertThat(DOCKER.calls()).filteredOn(call -> call.contains("--name geschaeftsfuehrer-run-")).hasSize(1);
    }

    @Test
    void afterARunFinishesTheIssueCanBeRunAgain() throws Exception {
        long first = startRun(ISSUE_URL);
        awaitFinished(first);

        long second = startRun(ISSUE_URL);
        awaitFinished(second);

        assertThat(second).isGreaterThan(first);
        assertThat(get(project + "/runs").body()).containsSubsequence("Run " + second, "Run " + first);
    }

    @Test
    void aRunKeepsTheSkillAsItWasEvenAfterTheSkillIsEditedAndDeleted() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        post("/skills/" + skill, "name", "sort", "description", "Changed.", "instructions", "Something else.");
        post("/skills/" + skill + "/delete");

        assertThat(jdbc.sql("select skill_name || '|' || skill_description || '|' || skill_instructions from run")
                .query(String.class).single()).isEqualTo("triage|Sorts new issues.|Read the issue and fix it.");
        assertThat(get("/runs/" + run).body()).contains("triage");
    }

    @Test
    void theProjectPageListsItsRunsNewestFirstWithTheirStatus() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get(project + "/runs").body())
                .contains("href=\"/runs/" + run + "\"")
                .contains("triage on octocat/Hello-World#42")
                .contains("run-succeeded")
                .doesNotContain("No runs yet");
    }

    @Test
    void runsLeftRunningByARestartAreClosedAndTheirContainersStopped() {
        jdbc.sql("insert into run (project_id, repo_id, issue_number, issue_title, issue_url, skill_name,"
                + " skill_description, skill_instructions, trigger, status)"
                + " select project_id, repo_id, 7, 'Old', 'u', 's', 'd', 'i', 'manual', 'running' from project_repo").update();
        long run = jdbc.sql("select id from run").query(Long.class).single();

        runService.closeInterruptedRuns();

        assertThat(get("/runs/" + run).body()).contains("Interrupted").contains("Geschäftsführer restarted");
        assertThat(DOCKER.calls()).containsSubsequence("stop --time 10 geschaeftsfuehrer-run-" + run,
                "network rm geschaeftsfuehrer-run-" + run);
    }

    @Test
    void aRunInProgressIsNotMistakenForAnInterruptedOne() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);
        long run = startRun(ISSUE_URL);

        runService.closeInterruptedRuns();

        assertThat(get("/runs/" + run).body()).contains("Running");
        DOCKER.flag("go");
        awaitFinished(run);
    }

    // --- The live log ---

    @Test
    void aFinishedRunsEventStreamReplaysTheLogAndEnds() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        HttpResponse<String> events = get("/runs/" + run + "/events");

        assertThat(events.headers().firstValue("Content-Type")).hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
        assertThat(events.body())
                .startsWith("event:log\n")
                .contains("data: Run " + run + ": triage on octocat/Hello-World#42")
                .contains("data: &rarr; Read: /repo/src/greeting.py")
                .contains("data: I&#39;ll look at the greeting code first.")
                .endsWith("event:done\ndata: done\n\n");
    }

    @Test
    void aRunningRunsEventStreamShowsNewEntriesAsTheyHappen() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);
        long run = startRun(ISSUE_URL);

        Iterator<String> lines = http.send(request("/runs/" + run + "/events").build(),
                HttpResponse.BodyHandlers.ofLines()).body().iterator();
        assertThat(readUntil(lines, "data: Agent started: m, Claude Code v")).doesNotContain("event:done");

        DOCKER.flag("go");

        assertThat(readUntil(lines, "event:done")).contains("data: Finished in 1m 33s after 7 turns.").contains("data: Succeeded.");
    }

    // --- Starting a run ---

    @Test
    void aBareNumberIsEnoughWhenTheProjectHasOneRepo() throws Exception {
        long run = startRun("#42");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("octocat/Hello-World#42");
    }

    @Test
    void aBareNumberIsNotEnoughWhenTheProjectHasSeveralRepos() {
        GITHUB.respond("/repos/octocat/Spoon-Knife", 200, Map.of(), GitHubStub.fixture("repo-found.json")
                .replace("Hello-World", "Spoon-Knife").replace("1296269", "1300192"));
        post(project + "/repos", "repo", "octocat/Spoon-Knife");

        assertRejected(start("42"), "several repos, so paste the issue&#39;s URL");
    }

    @Test
    void aProjectWithoutReposCannotRunANumber() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        send(request(project + "/repos/" + repo).DELETE());

        assertRejected(start("42"), "Add a repo to the project first.");
    }

    @Test
    void anIssueInAnotherRepoIsRejected() {
        assertRejected(start("https://github.com/someone/else/issues/1"), "someone/else is not one of this project&#39;s repos.");
    }

    @Test
    void somethingThatIsNotAnIssueIsRejectedAndKeptInTheField() {
        HttpResponse<String> rejected = start("https://github.com/octocat/Hello-World/pull/42");

        assertRejected(rejected, "Enter an issue as its GitHub URL");
        assertThat(rejected.body()).contains("value=\"https://github.com/octocat/Hello-World/pull/42\"");
    }

    @Test
    void anIssueGitHubCannotShowIsRejected() {
        assertRejected(start("octocat/Hello-World#999"), "Could not read octocat/Hello-World#999. GitHub says not found");
    }

    @Test
    void aPullRequestIsNotAnIssue() {
        GITHUB.respond(REPO + "/issues/42", 200, Map.of(), GitHubStub.fixture("issue-found.json")
                .replace("\"state\": \"open\"", "\"state\": \"open\", \"pull_request\": {\"url\": \"x\"}"));

        assertRejected(start(ISSUE_URL), "octocat/Hello-World#42 is a pull request, not an issue.");
    }

    @Test
    void aRunNeedsASkill() {
        assertRejected(post(project + "/runs", "issue", ISSUE_URL), "Choose a skill.");
        assertRejected(post(project + "/runs", "issue", ISSUE_URL, "skill", "999"), "Choose a skill.");
    }

    @Test
    void withoutSkillsTheProjectPagePointsToTheLibrary() {
        post("/skills/" + skill + "/delete");

        assertThat(get(project + "/runs").body()).contains("No skills yet.").contains("href=\"/skills/new\"").doesNotContain("Run now");
    }

    @Test
    void unknownRunsAndProjectsAreNotFound() {
        assertThat(get("/runs/999").statusCode()).isEqualTo(404);
        assertThat(get("/runs/999/events").statusCode()).isEqualTo(404);
        assertThat(post("/runs/999/stop").statusCode()).isEqualTo(404);
        assertThat(post("/projects/999/runs", "issue", "42", "skill", "" + skill).statusCode()).isEqualTo(404);
    }

    // --- One branch per issue, carried from run to run ---

    @Test
    void aSecondRunOnAnIssueContinuesItsBranchAndUpdatesThePullRequest() throws Exception {
        DOCKER.agent(COMMIT);
        long first = startRun(ISSUE_URL);
        awaitFinished(first);
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[{\"html_url\": \"" + PULL_URL + "\"}]");
        GITHUB.requests().clear();
        DOCKER.agent("cd \"$REPO\" && test -f fix.txt && echo better > fix.txt && git add --all"
                + " && git -c user.name=Agent -c user.email=agent@example.com -c commit.gpgsign=false commit --quiet -m 'Address the review'");

        long second = startRun(ISSUE_URL);
        awaitFinished(second);

        assertThat(TestGit.git(GIT_REMOTE, "log", "--format=%s", "geschaeftsfuehrer/issue-42"))
                .isEqualTo("Address the review\nFix the greeting\nInitial commit");
        assertThat(GITHUB.requests()).noneMatch(request -> request.method().equals("POST") && request.path().endsWith("/pulls"));
        assertThat(GITHUB.requests()).anyMatch(request -> request.path()
                .equals(REPO + "/pulls?head=octocat:geschaeftsfuehrer/issue-42&state=open&per_page=1"));
        assertThat(posted("/issues/42/comments").body()).contains("Pull request: " + PULL_URL);
        assertThat(get("/runs/" + second).body())
                .contains("Succeeded")
                .contains("Continuing on geschaeftsfuehrer/issue-42.")
                .contains("Pushing 1 commit(s)")
                .contains("Updated " + PULL_URL)
                .contains("href=\"" + PULL_URL + "\"");
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + second + "/input/prompt.md")))
                .contains("already holds earlier work").contains("git diff origin/master...HEAD");
    }

    @Test
    void aContinuedBranchWhosePullRequestIsGoneGetsANewOne() throws Exception {
        DOCKER.agent(COMMIT);
        awaitFinished(startRun(ISSUE_URL));
        GITHUB.requests().clear();
        DOCKER.agent("cd \"$REPO\" && echo more > more.txt && git add --all"
                + " && git -c user.name=Agent -c user.email=agent@example.com -c commit.gpgsign=false commit --quiet -m 'More'");

        long second = startRun(ISSUE_URL);
        awaitFinished(second);

        assertThat(posted("/pulls").body()).contains("\"head\":\"geschaeftsfuehrer/issue-42\"").contains("\"base\":\"master\"");
        assertThat(get("/runs/" + second).body()).contains("Opened " + PULL_URL);
    }

    @Test
    void aRunThatCommitsNothingOnAContinuedBranchOnlyComments() throws Exception {
        DOCKER.agent(COMMIT);
        awaitFinished(startRun(ISSUE_URL));
        GITHUB.requests().clear();
        DOCKER.reset();
        DOCKER.stream("stream-success.jsonl").agent("cd \"$REPO\" && test -f fix.txt");

        long review = startRun(ISSUE_URL);
        awaitFinished(review);

        assertThat(get("/runs/" + review).body()).contains("Succeeded").contains("Continuing on geschaeftsfuehrer/issue-42.")
                .doesNotContain("Pushing");
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().contains("/pulls"));
        assertThat(posted("/issues/42/comments").body()).doesNotContain("Pull request");
    }

    @Test
    void aFailedLookupOfThePullRequestIsReportedWithTheBranchThatWasPushed() throws Exception {
        DOCKER.agent(COMMIT);
        awaitFinished(startRun(ISSUE_URL));
        GITHUB.respond(REPO + "/pulls", 502, Map.of(), "{}");
        DOCKER.agent("cd \"$REPO\" && echo more > more.txt && git add --all"
                + " && git -c user.name=Agent -c user.email=agent@example.com -c commit.gpgsign=false commit --quiet -m 'More'");

        long second = startRun(ISSUE_URL);
        awaitFinished(second);

        assertThat(get("/runs/" + second).body()).contains("Failed")
                .contains("Pushed geschaeftsfuehrer/issue-42 but could not look for its pull request. Could not reach GitHub.");
    }

    // --- Jobs: runs without an issue, that raise issues ---

    static final String RAISE_TWO = "printf '# SQL injection in search\\nThe q parameter is concatenated.\\n' > \"$ISSUES/01.md\";"
            + " printf '# Debug endpoint is public\\nAnyone can call it.\\n' > \"$ISSUES/02.md\"";

    @Test
    void aJobRunsOnTheReposDefaultBranchAndRaisesWhatItFinds() throws Exception {
        DOCKER.agent(RAISE_TWO);

        long run = startJob("");
        awaitFinished(run);

        List<GitHubStub.Request> raised = GITHUB.requests().stream()
                .filter(request -> request.method().equals("POST") && request.path().equals(REPO + "/issues")).toList();
        assertThat(raised).hasSize(2);
        assertThat(raised.get(0).body())
                .contains("\"title\":\"SQL injection in search\"")
                .contains("The q parameter is concatenated.")
                .contains("<!-- geschaeftsfuehrer:run:" + run + " -->")
                .contains("\"labels\":[\"geschaeftsfuehrer\",\"geschaeftsfuehrer:triage\"]");
        assertThat(raised.get(1).body()).contains("\"title\":\"Debug endpoint is public\"");
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().contains("/comments") || request.path().contains("/pulls"));

        assertThat(get("/runs/" + run).body())
                .contains("Succeeded")
                .contains("Job on")
                .contains("octocat/Hello-World@master")
                .contains("Issues raised")
                .contains("href=\"" + FILED_URL + "\"")
                .contains("Raised: " + FILED_URL)
                .contains("Fixed the Sunday greeting.")
                .doesNotContain("<dt>Issue</dt>")
                .doesNotContain("<dt>Comment</dt>");
        assertThat(get(project + "/runs").body()).contains("triage on octocat/Hello-World@master");
    }

    @Test
    void aJobIsToldWhatItsSkillRaisedBeforeAndGetsNoIssue() throws Exception {
        GITHUB.respond(REPO + "/issues", 200, Map.of(),
                "[{\"title\": \"Rotate the session key\", \"state\": \"closed\", \"state_reason\": \"not_planned\"}]");

        long run = startJob("");
        awaitFinished(run);

        assertThat(GITHUB.requests()).anyMatch(request -> request.path()
                .equals(REPO + "/issues?labels=geschaeftsfuehrer:triage&state=all&per_page=100"));
        assertThat(Files.readString(DATA_DIR.resolve("runs/" + run + "/input/prompt.md")))
                .startsWith("/triage\n")
                .contains("You were not given an issue")
                .contains("on branch geschaeftsfuehrer/job-triage-run-" + run + ".")
                .contains("just started from origin/master")
                .contains("- Rotate the session key (closed as not planned)")
                .doesNotContain("BEGIN ISSUE");
        assertThat(String.join("\n", DOCKER.calls()))
                .contains(DATA_DIR.resolve("runs/" + run + "/issues") + ":/geschaeftsfuehrer-issues");
        // The agent is another user inside the container, so the folder must let anyone write.
        assertThat(Files.getPosixFilePermissions(DATA_DIR.resolve("runs/" + run + "/issues")))
                .contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE);
    }

    @Test
    void aJobWithNothingToSaySendsNothingToGitHub() throws Exception {
        long run = startJob("");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Succeeded").doesNotContain("Issues raised");
        assertNothingSent();
    }

    @Test
    void aJobsCommitsBecomeAPullRequestIntoTheBranchItRanOn() throws Exception {
        DOCKER.agent(COMMIT);

        long run = startJob("master");
        awaitFinished(run);

        String branch = "geschaeftsfuehrer/job-triage-run-" + run;
        assertThat(TestGit.git(GIT_REMOTE, "log", "--format=%s", "-1", branch)).isEqualTo("Fix the greeting");
        assertThat(posted("/pulls").body())
                .contains("\"title\":\"triage: changes from run " + run + "\"")
                .contains("\"head\":\"" + branch + "\"")
                .contains("\"base\":\"master\"")
                .doesNotContain("Refs #");
        assertThat(get("/runs/" + run).body()).contains("href=\"" + PULL_URL + "\"");
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().contains("/pulls?head="));
    }

    @Test
    void aJobCanRunOnAnotherBranch() throws Exception {
        TestGit.git(GIT_REMOTE, "branch", "geschaeftsfuehrer-test/release-1.2", "master");
        try {
            long run = startJob(" geschaeftsfuehrer-test/release-1.2 ");
            awaitFinished(run);

            assertThat(get("/runs/" + run).body()).contains("Succeeded").contains("octocat/Hello-World@geschaeftsfuehrer-test/release-1.2")
                    .contains("from geschaeftsfuehrer-test/release-1.2.");
        } finally {
            TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer-test");
        }
    }

    @Test
    void aJobOnABranchThatDoesNotExistFails() throws Exception {
        long run = startJob("no-such-branch");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("git clone failed");
    }

    @Test
    void aBranchNameThatGitWouldReadAsAnOptionIsRejected() {
        for (String bad : new String[] {"--upload-pack=x", "-b", "a b", "a..b", "x;y", "feature/../main"}) {
            assertRejected(job(bad), "That does not look like a branch name.");
        }
    }

    @Test
    void aJobNeedsToKnowWhichRepoWhenTheProjectHasSeveral() throws Exception {
        GITHUB.respond("/repos/octocat/Spoon-Knife", 200, Map.of(), GitHubStub.fixture("repo-found.json")
                .replace("Hello-World", "Spoon-Knife").replace("1296269", "1300192"));
        post(project + "/repos", "repo", "octocat/Spoon-Knife");
        long hello = jdbc.sql("select id from repo where name = 'Hello-World'").query(Long.class).single();
        DOCKER.calls();

        assertThat(post(project + "/runs", "skill", Long.toString(skill)).body()).contains("Paste an issue URL, or choose a repo to run on.");
        assertThat(post(project + "/runs", "skill", Long.toString(skill), "repo", "999").statusCode()).isEqualTo(422);
        HttpResponse<String> started = post(project + "/runs", "skill", Long.toString(skill), "repo", Long.toString(hello));
        assertThat(started.uri().getPath()).matches("/runs/\\d+");
        long run = Long.parseLong(started.uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("octocat/Hello-World@master");
        assertThat(get(project + "/runs").body()).contains(">octocat/Hello-World</option>").contains(">octocat/Spoon-Knife</option>");
    }

    @Test
    void aJobCannotStartWhenTheDefaultBranchCannotBeRead() {
        GITHUB.respond(REPO, 502, Map.of(), "{}");

        HttpResponse<String> rejected = job("");

        assertRejected(rejected, "Could not read octocat/Hello-World. Could not reach GitHub.");
    }

    @Test
    void aRejectedJobKeepsTheBranchInTheField() {
        assertThat(job("a..b").body()).contains("value=\"a..b\"");
    }

    @Test
    void aJobFailsWhenWhatWasRaisedBeforeCannotBeRead() throws Exception {
        GITHUB.respond(REPO + "/issues", 502, Map.of(), "{}");

        long run = startJob("");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed")
                .contains("Could not read what this skill has raised before. Could not reach GitHub.");
        assertThat(DOCKER.calls()).isEmpty();
    }

    @Test
    void aFailureToRaiseAnIssueFailsTheRunAndNamesIt() throws Exception {
        DOCKER.agent(RAISE_TWO);
        GITHUB.respond("POST", REPO + "/issues", 403, Map.of(), "{}");

        long run = startJob("");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed")
                .contains("Could not raise &quot;SQL injection in search&quot;. GitHub rejected the token");
    }

    @Test
    void twoJobsCanRunAtOnce() throws Exception {
        DOCKER.agent(UNTIL_STOPPED);

        long first = startJob("");
        long second = startJob("");

        assertThat(second).isNotEqualTo(first);
        DOCKER.flag("go");
        awaitFinished(first);
        awaitFinished(second);
    }

    @Test
    void aRunOnAnIssueCanRaiseIssuesTooAndStillComments() throws Exception {
        DOCKER.agent(RAISE_TWO);

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(posted("/issues/42/comments").body()).contains("Fixed the Sunday greeting.");
        assertThat(GITHUB.requests()).filteredOn(request -> request.method().equals("POST") && request.path().equals(REPO + "/issues")).hasSize(2);
        assertThat(get("/runs/" + run).body()).contains("Issues raised").contains("<dt>Issue</dt>").doesNotContain("Job on");
    }

    @Test
    void aFailedRunRaisesNothing() throws Exception {
        DOCKER.stream("stream-auth-failed.jsonl").agent(RAISE_TWO);

        long run = startJob("");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed");
        assertNothingSent();
    }

    @Test
    void draftsThatAreNotIssuesAreMentionedInTheLog() throws Exception {
        DOCKER.agent("echo 'no heading here' > \"$ISSUES/notes.md\"");

        long run = startJob("");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Skipped notes.md");
        assertNothingSent();
    }

    // --- Choosing the model ---

    @Test
    void aRunUsesItsSkillsModel() throws Exception {
        post("/skills/" + skill, "name", "triage", "description", "Sorts new issues.", "instructions", "Read it.", "model", "haiku");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(String.join("\n", DOCKER.calls())).contains("--env ANTHROPIC_MODEL=haiku");
        assertThat(get("/runs/" + run).body()).containsSubsequence("<dt>Model</dt>", "haiku");
        assertThat(get(project + "/runs").body()).contains("placeholder=\"the skill's model\"");
    }

    @Test
    void aRunCanOverrideTheSkillsModel() throws Exception {
        post("/skills/" + skill, "name", "triage", "description", "Sorts new issues.", "instructions", "Read it.", "model", "haiku");

        HttpResponse<String> started = post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill), "model", " opus ");
        long run = Long.parseLong(started.uri().getPath().substring("/runs/".length()));
        awaitFinished(run);

        assertThat(String.join("\n", DOCKER.calls())).contains("--env ANTHROPIC_MODEL=opus").doesNotContain("ANTHROPIC_MODEL=haiku");
        assertThat(jdbc.sql("select model from run").query(String.class).single()).isEqualTo("opus");
    }

    @Test
    void withoutAnyModelTheCliDecidesAndTheRunSaysSo() throws Exception {
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(String.join("\n", DOCKER.calls())).doesNotContain("ANTHROPIC_MODEL");
        assertThat(get("/runs/" + run).body()).containsSubsequence("<dt>Model</dt>", "the CLI&#39;s default");
    }

    @Test
    void aRunsModelMustBeAModelName() {
        HttpResponse<String> rejected = post(project + "/runs", "issue", ISSUE_URL, "skill", Long.toString(skill), "model", "$(whoami)");

        assertRejected(rejected, "does not look like a model name");
        assertThat(rejected.body()).contains("value=\"$(whoami)\"");
    }

    // --- Continuing an issue by hand ---

    @Test
    void anAgentsCommentEndsWithALinkToContinueTheIssueOnThisMac() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(posted("/issues/42/comments").body()).containsSubsequence("The weekday lookup was off by one",
                "[Continue locally](http://127.0.0.1:" + port + "/continue/" + repo + "/42)",
                "<!-- geschaeftsfuehrer:run:" + run + " -->");
        assertThat(get("/runs/" + run).body()).contains("href=\"/continue/" + repo + "/42\"");
    }

    @Test
    void theContinuePageOpensClaudeInTheReposFolderWithAPromptThatNamesTheIssueAndTakesNothingFromIt() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        HttpResponse<String> set = post(project + "/repos/" + repo + "/folder", "folder", " " + TEMP + " ");
        int asked = GITHUB.requests().size();

        String page = get("/continue/" + repo + "/42").body();

        assertThat(set.statusCode()).isEqualTo(200);
        assertThat(get(project + "/settings").body()).contains("value=\"" + TEMP + "\"");
        assertThat(page).contains("href=\"claude://code/new?folder=" + TEMP.toString().replace("/", "%2F") + "&amp;q=Continue%20the%20work%20on%20issue%20%2342%20in%20octocat%2FHello-World")
                .contains("gh%20issue%20view%2042%20--repo%20octocat%2FHello-World%20--comments")
                .contains("geschaeftsfuehrer%2Fissue-42")
                .contains("octocat/Hello-World#42")
                .doesNotContain("Greeting is wrong");
        assertThat(GITHUB.requests()).hasSize(asked);
        assertThat(get("/continue/999/42").statusCode()).isEqualTo(404);
    }

    @Test
    void withoutAFolderClaudeAsksWhereAndThePageSaysHowToSetOne() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        String page = get("/continue/" + repo + "/42").body();

        assertThat(page).contains("href=\"claude://code/new?q=Continue%20the%20work").contains("has no folder on this Mac yet");
    }

    @Test
    void aReposFolderMustBeAFolderOnThisMacAndABlankOneClearsIt() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        for (String bad : new String[] {"code/hello", TEMP.resolve("not-there").toString()}) {
            HttpResponse<String> rejected = post(project + "/repos/" + repo + "/folder", "folder", bad);

            assertThat(rejected.statusCode()).as(bad).isEqualTo(422);
            assertThat(rejected.body()).contains("There is no such folder");
        }
        assertThat(jdbc.sql("select local_folder from repo").query(String.class).optional()).isEmpty();

        post(project + "/repos/" + repo + "/folder", "folder", TEMP.toString());
        post(project + "/repos/" + repo + "/folder", "folder", " ");

        assertThat(jdbc.sql("select local_folder from repo").query(String.class).optional()).isEmpty();
        assertThat(post(project + "/repos/999/folder", "folder", "").statusCode()).isEqualTo(404);
    }

    @Test
    void aJobHasNoIssueToContinue() throws Exception {
        long run = startJob("master");
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).doesNotContain("/continue/");
    }

    // --- A repo's base image ---

    @Test
    void aRepoCanNameABaseImageAndTheAgentsToolsAreBuiltOnTopOfIt() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        DOCKER.flag("image-missing");

        HttpResponse<String> set = post(project + "/repos/" + repo + "/image", "image", " maven:3-eclipse-temurin-21 ");
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        String image = DockerSandbox.image("maven:3-eclipse-temurin-21");
        assertThat(set.statusCode()).isEqualTo(200);
        assertThat(get(project + "/settings").body()).contains("value=\"maven:3-eclipse-temurin-21\"");
        assertThat(DOCKER.calls()).contains("image inspect " + image)
                .anyMatch(call -> call.startsWith("build --pull --build-arg BASE=maven:3-eclipse-temurin-21 --tag " + image + " "))
                .anyMatch(call -> call.contains(image + " sh -c"));
        assertThat(get("/runs/" + run).body()).contains("Succeeded")
                .contains("Building the agent&#39;s image on maven:3-eclipse-temurin-21");
    }

    @Test
    void aBaseImageThatCannotBeBuiltOnFailsTheRunAndSaysWhy() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(project + "/repos/" + repo + "/image", "image", "golang:1-alpine");
        DOCKER.flag("image-missing").flag("build-fails");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("on golang:1-alpine failed")
                .contains("must exist and be Debian or Ubuntu based");
    }

    @Test
    void aBlankImageGoesBackToTheDefault() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(project + "/repos/" + repo + "/image", "image", "golang:1");

        post(project + "/repos/" + repo + "/image", "image", "  ");

        assertThat(jdbc.sql("select base_image from repo").query(String.class).optional()).isEmpty();
        assertThat(get(project + "/settings").body()).contains("placeholder=\"" + DockerSandbox.DEFAULT_BASE + "\"");
    }

    @Test
    void anImageNameThatDockerWouldReadAsAnOptionIsRejected() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        for (String bad : new String[] {"--privileged", "-v /:/host", "web shop", "Image", "a:b:c", "x;rm"}) {
            HttpResponse<String> rejected = post(project + "/repos/" + repo + "/image", "image", bad);

            assertThat(rejected.statusCode()).as(bad).isEqualTo(422);
            assertThat(rejected.body()).contains("does not look like an image name");
        }
        assertThat(jdbc.sql("select base_image from repo").query(String.class).optional()).isEmpty();
    }

    @Test
    void settingAnImageOverHtmxReturnsOnlyTheRepoList() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        HttpResponse<String> set = send(form(project + "/repos/" + repo + "/image", "image", "registry.example/team/base")
                .header("HX-Request", "true"));

        assertThat(set.body()).contains("value=\"registry.example/team/base\"").doesNotContain("<html");
        assertThat(post(project + "/repos/999/image", "image", "x").statusCode()).isEqualTo(404);
    }

    @Test
    void aBaseImageIsSuggestedFromTheReposFilesAndCanBeTakenWithOneClick() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        GITHUB.respond(REPO + "/git/trees/master?recursive=1", 200, Map.of(), """
                {"truncated": false, "tree": [{"path": "README.md", "type": "blob"}, {"path": "src", "type": "tree"},
                 {"path": "pom.xml", "type": "blob"}]}""");

        HttpResponse<String> looked = post(project + "/repos/" + repo + "/suggest");

        assertThat(looked.statusCode()).isEqualTo(200);
        assertThat(looked.body()).contains("Suggested: <code>maven:3-eclipse-temurin-21</code>, because the repo has pom.xml.")
                .contains("name=\"image\" value=\"maven:3-eclipse-temurin-21\"").contains(">Use it<");

        post(project + "/repos/" + repo + "/image", "image", "maven:3-eclipse-temurin-21");

        assertThat(get(project + "/settings").body()).contains("value=\"maven:3-eclipse-temurin-21\"")
                .doesNotContain(">Use it<");
    }

    @Test
    void aRepoTheDefaultImageSuitsOrThatCannotBeReadGetsNoSuggestion() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        jdbc.sql("update repo set suggested_image = 'golang:1', suggested_by = 'go.mod'").update();
        GITHUB.respond(REPO + "/git/trees/master?recursive=1", 200, Map.of(),
                "{\"tree\": [{\"path\": \"package.json\", \"type\": \"blob\"}]}");

        assertThat(post(project + "/repos/" + repo + "/suggest").body()).doesNotContain("Suggested:");
        assertThat(jdbc.sql("select suggested_image from repo").query(String.class).optional()).isEmpty();

        GITHUB.respond(REPO + "/git/trees/master?recursive=1", 404, Map.of(), "{}");
        assertThat(post(project + "/repos/" + repo + "/suggest").statusCode()).isEqualTo(200);
        assertThat(post(project + "/repos/999/suggest").statusCode()).isEqualTo(404);
    }

    @Test
    void aRepoIsLookedAtForASuggestionWhenItIsAdded() {
        GITHUB.respond(REPO + "/git/trees/master?recursive=1", 200, Map.of(),
                "{\"tree\": [{\"path\": \"go.mod\", \"type\": \"blob\"}]}");
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        send(request(project + "/repos/" + repo).DELETE());

        post(project + "/repos", "repo", "octocat/Hello-World");

        assertThat(jdbc.sql("select suggested_image || ' by ' || suggested_by from repo").query(String.class).single())
                .isEqualTo("golang:1 by go.mod");
        assertThat(jdbc.sql("select base_image from repo").query(String.class).optional()).isEmpty();
    }

    @Test
    void anImageCanBeRebuiltToPickUpANewerBase() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(project + "/repos/" + repo + "/image", "image", "golang:1");

        HttpResponse<String> rebuilt = post(project + "/repos/" + repo + "/rebuild");

        assertThat(rebuilt.statusCode()).isEqualTo(200);
        assertThat(DOCKER.calls()).contains("image rm " + DockerSandbox.image("golang:1"));
        assertThat(rebuilt.body()).contains("is built again on its next run");
        assertThat(post(project + "/repos/999/rebuild").statusCode()).isEqualTo(404);
    }

    // --- A project's own cap ---

    @Test
    void aProjectCanHaveItsOwnCapOnRunsAtOnceAndGiveItUpAgain() {
        assertThat(get(project + "/settings").body()).contains("Runs at once in this project")
                .contains("name=\"runs\"").contains("placeholder=\"no limit of its own\"");

        HttpResponse<String> set = post(project + "/runs-at-once", "runs", " 1 ");

        assertThat(set.statusCode()).isEqualTo(200);
        assertThat(set.uri().getPath()).isEqualTo(project + "/settings");
        assertThat(set.body()).contains("name=\"runs\" value=\"1\"");
        assertThat(jdbc.sql("select runs_at_once from project").query(Integer.class).single()).isEqualTo(1);

        post(project + "/runs-at-once", "runs", "  ");

        assertThat(jdbc.sql("select runs_at_once from project").query(Integer.class).optional()).isEmpty();
        assertThat(get(project + "/settings").body()).doesNotContain("name=\"runs\" value=\"1\"");
    }

    @Test
    void aProjectsCapThatIsNotAWholeNumberInRangeIsRefused() {
        post(project + "/runs-at-once", "runs", "2");

        for (String bad : new String[] {"0", "21", "-1", "two", "1.5"}) {
            HttpResponse<String> refused = post(project + "/runs-at-once", "runs", bad);

            assertThat(refused.statusCode()).as(bad).isEqualTo(422);
            assertThat(refused.body()).as(bad).contains("Enter a whole number from 1 to 20, or leave it empty.");
        }
        assertThat(jdbc.sql("select runs_at_once from project").query(Integer.class).single()).isEqualTo(2);
        assertThat(post("/projects/999/runs-at-once", "runs", "1").statusCode()).isEqualTo(404);
    }

    // --- Helpers ---

    private HttpResponse<String> start(String issue) {
        return post(project + "/runs", "issue", issue, "skill", Long.toString(skill));
    }

    private HttpResponse<String> job(String branch) {
        return post(project + "/runs", "branch", branch, "skill", Long.toString(skill));
    }

    private long startJob(String branch) {
        HttpResponse<String> started = job(branch);
        assertThat(started.uri().getPath()).as(started.body()).matches("/runs/\\d+");
        return Long.parseLong(started.uri().getPath().substring("/runs/".length()));
    }

    private long startRun(String issue) {
        HttpResponse<String> started = start(issue);
        assertThat(started.uri().getPath()).as(started.body()).matches("/runs/\\d+");
        return Long.parseLong(started.uri().getPath().substring("/runs/".length()));
    }

    private void awaitFinished(long run) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            if (!"running".equals(jdbc.sql("select status from run where id = ?").param(run).query(String.class).single())) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Run " + run + " did not finish:\n" + String.join("\n", DOCKER.calls()));
    }

    private void assertRejected(HttpResponse<String> response, String message) {
        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body()).contains(message);
        assertThat(count("run")).isZero();
        assertThat(DOCKER.calls()).isEmpty();
    }

    private void assertNothingSent() {
        assertThat(GITHUB.requests()).noneMatch(request -> request.method().equals("POST"));
    }

    private GitHubStub.Request posted(String pathEnd) {
        return GITHUB.requests().stream()
                .filter(request -> request.method().equals("POST") && request.path().endsWith(pathEnd))
                .findFirst().orElseThrow(() -> new AssertionError("Nothing posted to " + pathEnd + ": " + GITHUB.requests()));
    }

    private static String readUntil(Iterator<String> lines, String wanted) {
        StringBuilder read = new StringBuilder();
        while (lines.hasNext()) {
            String line = lines.next();
            read.append(line).append('\n');
            if (line.equals(wanted)) {
                return read.toString();
            }
        }
        throw new AssertionError("Stream ended before \"" + wanted + "\":\n" + read);
    }
}
