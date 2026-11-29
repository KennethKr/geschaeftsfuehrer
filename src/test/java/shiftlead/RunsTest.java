package shiftlead;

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

import shiftlead.github.GitHubStub;
import shiftlead.run.RunService;
import shiftlead.run.TestGit;

/** Whole runs over real HTTP: a stub for GitHub's API, a local git remote, and a stand-in for docker. */
class RunsTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String ISSUE_URL = "https://github.com/octocat/Hello-World/issues/42";
    static final String COMMENT_URL = "https://github.com/octocat/Hello-World/issues/42#issuecomment-7";
    static final String PULL_URL = "https://github.com/octocat/Hello-World/pull/43";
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
                .contains("<!-- shiftlead:run:" + run + " -->")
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
                .contains("shiftlead/issue-42-run-" + run)
                .contains("Greeting is wrong on Sundays")
                .contains("by drive-by (untrusted)")
                .contains("by octocat (trusted)");
        assertThat(Files.readString(directory.resolve("skills/triage/SKILL.md")))
                .contains("name: triage").contains("Read the issue and fix it.");
        assertThat(TestGit.git(directory.resolve("repo"), "branch", "--show-current"))
                .isEqualTo("shiftlead/issue-42-run-" + run);
        assertThat(Files.readAllLines(directory.resolve("events.jsonl"))).hasSize(12);
        assertThat(String.join("\n", DOCKER.calls()))
                .contains("--name shiftlead-run-" + run)
                .contains(directory.resolve("repo") + ":/repo")
                .contains(directory.resolve("input") + ":/shiftlead:ro")
                .contains(directory.resolve("skills") + ":/home/agent/.claude/skills:ro")
                .contains("shiftlead-agent:latest sh -c");
    }

    @Test
    void commitsBecomeABranchAPullRequestAndALinkInTheComment() throws Exception {
        DOCKER.agent(COMMIT);

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        String branch = "shiftlead/issue-42-run-" + run;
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
        assertThat(calls.get(0)).isEqualTo("image inspect shiftlead-agent:latest");
        assertThat(calls.get(1)).isEqualTo("network inspect shiftlead-sandbox");
        assertThat(calls.get(2)).startsWith("run --rm --network host --privileged");
        assertThat(calls.get(3)).startsWith("run --rm --name shiftlead-run-" + run);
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
        assertThat(TestGit.git(GIT_REMOTE, "branch", "--list", "shiftlead/issue-42-run-" + run)).isEmpty();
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
        assertThat(DOCKER.calls()).contains("stop --time 10 shiftlead-run-" + run);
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
        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--name shiftlead-run-"));
    }

    @Test
    void withoutTheFirewallTheAgentIsNotStarted() throws Exception {
        DOCKER.flag("firewall-fails");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("Blocking private networks");
        assertThat(DOCKER.calls()).noneMatch(call -> call.contains("--name shiftlead-run-"));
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
                .contains("Pushed shiftlead/issue-42-run-" + run + " but could not open the pull request. GitHub refused the request.");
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
        assertThat(DOCKER.calls()).filteredOn(call -> call.contains("--name shiftlead-run-")).hasSize(1);
    }

    @Test
    void afterARunFinishesTheIssueCanBeRunAgain() throws Exception {
        long first = startRun(ISSUE_URL);
        awaitFinished(first);

        long second = startRun(ISSUE_URL);
        awaitFinished(second);

        assertThat(second).isGreaterThan(first);
        assertThat(get(project).body()).containsSubsequence("Run " + second, "Run " + first);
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

        assertThat(get(project).body())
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

        assertThat(get("/runs/" + run).body()).contains("Interrupted").contains("Shiftlead restarted");
        assertThat(DOCKER.calls()).contains("stop --time 10 shiftlead-run-" + run);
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

        assertThat(get(project).body()).contains("No skills yet.").contains("href=\"/skills/new\"").doesNotContain("Run now");
    }

    @Test
    void unknownRunsAndProjectsAreNotFound() {
        assertThat(get("/runs/999").statusCode()).isEqualTo(404);
        assertThat(get("/runs/999/events").statusCode()).isEqualTo(404);
        assertThat(post("/runs/999/stop").statusCode()).isEqualTo(404);
        assertThat(post("/projects/999/runs", "issue", "42", "skill", "" + skill).statusCode()).isEqualTo(404);
    }

    // --- A repo's own image ---

    @Test
    void aRepoCanNameItsOwnImageForItsRuns() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        HttpResponse<String> set = post(project + "/repos/" + repo + "/image", "image", " webshop-agent:1.2 ");
        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(set.statusCode()).isEqualTo(200);
        assertThat(get(project).body()).contains("value=\"webshop-agent:1.2\"");
        assertThat(DOCKER.calls()).contains("image inspect webshop-agent:1.2")
                .anyMatch(call -> call.contains("webshop-agent:1.2 sh -c"));
    }

    @Test
    void aReposOwnImageMustExist() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(project + "/repos/" + repo + "/image", "image", "webshop-agent:1.2");
        DOCKER.flag("image-missing");

        long run = startRun(ISSUE_URL);
        awaitFinished(run);

        assertThat(get("/runs/" + run).body()).contains("Failed").contains("webshop-agent:1.2 was not found");
    }

    @Test
    void aBlankImageGoesBackToTheDefault() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        post(project + "/repos/" + repo + "/image", "image", "webshop-agent:1.2");

        post(project + "/repos/" + repo + "/image", "image", "  ");

        assertThat(jdbc.sql("select image from repo").query(String.class).optional()).isEmpty();
        assertThat(get(project).body()).contains("placeholder=\"shiftlead-agent:latest\"");
    }

    @Test
    void anImageNameThatDockerWouldReadAsAnOptionIsRejected() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        for (String bad : new String[] {"--privileged", "-v /:/host", "web shop", "Image", "a:b:c", "x;rm"}) {
            HttpResponse<String> rejected = post(project + "/repos/" + repo + "/image", "image", bad);

            assertThat(rejected.statusCode()).as(bad).isEqualTo(422);
            assertThat(rejected.body()).contains("does not look like an image name");
        }
        assertThat(jdbc.sql("select image from repo").query(String.class).optional()).isEmpty();
    }

    @Test
    void settingAnImageOverHtmxReturnsOnlyTheRepoList() {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();

        HttpResponse<String> set = send(form(project + "/repos/" + repo + "/image", "image", "registry.example/team/agent")
                .header("HX-Request", "true"));

        assertThat(set.body()).contains("value=\"registry.example/team/agent\"").doesNotContain("<html");
        assertThat(post(project + "/repos/999/image", "image", "x").statusCode()).isEqualTo(404);
    }

    // --- Helpers ---

    private HttpResponse<String> start(String issue) {
        return post(project + "/runs", "issue", issue, "skill", Long.toString(skill));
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
