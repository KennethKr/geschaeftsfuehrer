package geschaeftsfuehrer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;

import geschaeftsfuehrer.agent.AgentClock;
import geschaeftsfuehrer.github.GitHubStub;
import geschaeftsfuehrer.run.TestGit;
import geschaeftsfuehrer.secrets.AppKeyTest;
import geschaeftsfuehrer.secrets.SecretStore;
import geschaeftsfuehrer.web.GitHubAppController;

/** Creating a GitHub App for an organisation and acting as it, over real HTTP with a stand-in for GitHub. */
class GitHubAppTest extends AppTestBase {

    static final String REPO = "/repos/octocat/Hello-World";
    static final String INSTALL_TOKEN = "ghs_installation-never-logged";
    static final String BOT = "geschaeftsfuehrer-octocat[bot]";
    static String pem;

    @Autowired
    SecretStore secrets;
    @Autowired
    AgentClock clock;

    /** Does not follow redirects: the flow sends the browser to GitHub, which the test must not visit. */
    final HttpClient browser = HttpClient.newHttpClient();
    String project;

    @BeforeAll
    static void key() throws Exception {
        AppKeyTest.generateAKey();
        pem = AppKeyTest.githubPem();
    }

    @BeforeEach
    void projectInAnOrganisation() {
        GITHUB.respond(REPO, 200, Map.of(), GitHubStub.fixture("repo-found.json").replace("\"type\": \"User\"", "\"type\": \"Organization\""));
        GITHUB.respond("POST", "/app-manifests/abc123/conversions", 201, Map.of(), created("octocat"));
        GITHUB.respond("/users/geschaeftsfuehrer-octocat%5Bbot%5D", 200, Map.of(), "{\"id\": 55555}");
        GITHUB.respond("/orgs/octocat/installation", 200, Map.of(), "{\"id\": 98765}");
        tokenExpiringIn(60);
        GITHUB.respondWithFixture(REPO + "/issues/42", "issue-found.json");
        GITHUB.respond(REPO + "/issues/42/comments", 200, Map.of(), "[]");
        GITHUB.respond("POST", REPO + "/issues/42/comments", 201, Map.of(), "{\"html_url\": \"https://github.com/c\"}");
        GITHUB.respond(REPO + "/pulls", 200, Map.of(), "[]");
        TestGit.deleteBranches(GIT_REMOTE, "geschaeftsfuehrer");
        DOCKER.stream("stream-success.jsonl");
        project = post("/projects", "repo", "octocat/Hello-World").uri().getPath();
        post("/skills", "name", "triage", "description", "Sorts.", "instructions", "Sort it.");
        GITHUB.requests().clear();
    }

    // --- Before there is an app ---

    @Test
    void aProjectActsAsThePersonUntilToldOtherwiseAndOffersToCreateAnApp() {
        assertThat(get(project + "/settings").body())
                .contains("This project acts as <strong>you, with your personal token</strong>.")
                .contains("has no GitHub App yet.")
                .contains("Create a GitHub App for octocat");
    }

    @Test
    void actingAsAnAppIsRefusedWhileThereIsNone() {
        HttpResponse<String> refused = post(project + "/identity", "identity", "app");

        assertThat(refused.statusCode()).isEqualTo(422);
        assertThat(refused.body()).contains("There is no GitHub App for octocat yet. Create one first.");
        assertThat(jdbc.sql("select identity from project").query(String.class).single()).isEqualTo("token");
    }

    // --- Creating ---

    @Test
    void creatingSendsTheBrowserToGitHubWithTheAppFilledIn() {
        HttpResponse<String> page = post(project + "/github-app", "owner", "octocat");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body())
                .containsPattern("action=\"https://github\\.example/organizations/octocat/settings/apps/new\\?state=[0-9a-f]{32}\"")
                .contains("name=\"manifest\"")
                .contains("&quot;name&quot;:&quot;geschaeftsfuehrer-octocat&quot;")
                .contains("&quot;redirect_url&quot;:&quot;http://127.0.0.1:" + port + "/github-app/created&quot;")
                .contains("&quot;setup_url&quot;:&quot;http://127.0.0.1:" + port + "/github-app/installed&quot;")
                .contains("&quot;public&quot;:false")
                .contains("&quot;default_events&quot;:[]")
                .contains("&quot;issues&quot;:&quot;write&quot;").contains("&quot;contents&quot;:&quot;write&quot;")
                .contains("&quot;pull_requests&quot;:&quot;write&quot;")
                .contains("&quot;organization_projects&quot;:&quot;write&quot;")
                .contains("&quot;metadata&quot;:&quot;read&quot;")
                .doesNotContain("hook_attributes").doesNotContain("administration");
    }

    @Test
    void theAppsNameFitsGitHubsLimit() {
        assertThat(GitHubAppController.manifest("An-Organisation-With-A-Very-Long-Name", "http://127.0.0.1:1"))
                .contains("\"name\":\"geschaeftsfuehrer-an-organisation-\",");
    }

    @Test
    void anAppCanOnlyBeCreatedForAnOrganisationThatOwnsOneOfTheProjectsRepos() {
        assertThat(post(project + "/github-app", "owner", "someone-else").body())
                .contains("This project has no repo owned by someone-else.");

        GITHUB.respondWithFixture(REPO, "repo-found.json");
        HttpResponse<String> personal = post(project + "/github-app", "owner", "OCTOCAT");
        assertThat(personal.statusCode()).isEqualTo(422);
        assertThat(personal.body()).contains("octocat is a personal account. An app can only be created for an organisation.");

        GITHUB.respond(REPO, 502, Map.of(), "{}");
        assertThat(post(project + "/github-app", "owner", "octocat").body())
                .contains("Could not read octocat/Hello-World. Could not reach GitHub.");
        assertThat(post("/projects/999/github-app", "owner", "octocat").statusCode()).isEqualTo(404);
    }

    @Test
    void whenGitHubSendsTheBrowserBackTheAppAndItsKeyAreKeptAndTheBrowserGoesOnToInstallIt(CapturedOutput output) throws Exception {
        String state = startCreating();

        HttpResponse<String> back = visit("/github-app/created?code=abc123&state=" + state);

        assertThat(back.statusCode()).isEqualTo(302);
        assertThat(back.headers().firstValue("Location"))
                .contains("https://github.example/apps/geschaeftsfuehrer-octocat/installations/new?state=" + state);
        assertThat(jdbc.sql("select owner || '|' || app_id || '|' || slug || '|' || bot_id || '|' || coalesce(installation_id, 'none') from github_app")
                .query(String.class).single()).isEqualTo("octocat|1234567|geschaeftsfuehrer-octocat|55555|none");
        // The key is in the secret store, encoded to one line, and nowhere else.
        assertThat(secrets.read("geschaeftsfuehrer-app-1234567"))
                .contains(Base64.getEncoder().encodeToString(pem.getBytes()));
        assertThat(output.getAll()).doesNotContain("BEGIN RSA PRIVATE KEY");
        assertThat(get(project + "/settings").body()).contains(">" + BOT + "<").contains("is not installed yet.")
                .contains("href=\"https://github.example/apps/geschaeftsfuehrer-octocat/installations/new\"");
    }

    @Test
    void aCallbackNobodyAskedForIsRefused() throws Exception {
        startCreating();

        assertThat(visit("/github-app/created?code=abc123&state=0123456789abcdef0123456789abcdef").statusCode()).isEqualTo(400);
        assertThat(count("github_app")).isZero();
        assertThat(GITHUB.requests()).noneMatch(request -> request.path().contains("/app-manifests/"));
    }

    @Test
    void anAppGitHubDoesNotHandOverOrCreatedForSomeoneElseIsNotKept() throws Exception {
        String state = startCreating();

        HttpResponse<String> used = visit("/github-app/created?code=used&state=" + state);
        assertThat(used.statusCode()).isEqualTo(422);
        assertThat(used.body()).contains("GitHub did not hand over the new app. Try creating it again.");

        GITHUB.respond("POST", "/app-manifests/abc123/conversions", 201, Map.of(), created("another-org"));
        HttpResponse<String> wrong = visit("/github-app/created?code=abc123&state=" + state);
        assertThat(wrong.statusCode()).isEqualTo(422);
        assertThat(wrong.body()).contains("The app was created for another-org, not octocat.");
        assertThat(count("github_app")).isZero();
    }

    @Test
    void anAppWhoseBotAccountCannotBeLookedUpStillWorks() throws Exception {
        GITHUB.respond("/users/geschaeftsfuehrer-octocat%5Bbot%5D", 404, Map.of(), "{}");
        String state = startCreating();

        visit("/github-app/created?code=abc123&state=" + state);

        assertThat(jdbc.sql("select bot_id from github_app").query(Long.class).optional()).isEmpty();
    }

    // --- Installing ---

    @Test
    void afterInstallingGitHubIsAskedWhereTheAppIsInstalledAndTheBrowserReturnsToTheProject() throws Exception {
        String state = startCreating();
        visit("/github-app/created?code=abc123&state=" + state);

        HttpResponse<String> back = visit("/github-app/installed?installation_id=1&setup_action=install&state=" + state);

        assertThat(back.statusCode()).isEqualTo(302);
        assertThat(back.headers().firstValue("Location")).hasValueSatisfying(to -> assertThat(to).endsWith(project + "/settings"));
        // The id comes from GitHub, asked as the app, not from the address the browser arrived with.
        assertThat(jdbc.sql("select installation_id from github_app").query(Long.class).single()).isEqualTo(98765);
        assertThat(get(project + "/settings").body()).contains(">" + BOT + "<").contains("is installed.").doesNotContain("is not installed yet.");
    }

    @Test
    void aReturnFromInstallingWithoutAKnownStateChecksEveryAppAndGoesHome() throws Exception {
        createApp();
        jdbc.sql("update github_app set installation_id = null").update();

        HttpResponse<String> back = visit("/github-app/installed?installation_id=1");

        assertThat(back.headers().firstValue("Location")).hasValueSatisfying(to -> assertThat(to).endsWith("/"));
        assertThat(jdbc.sql("select installation_id from github_app").query(Long.class).single()).isEqualTo(98765);
    }

    @Test
    void checkingAgainNoticesThatTheAppWasRemoved() throws Exception {
        createApp();
        GITHUB.respond("/orgs/octocat/installation", 404, Map.of(), "{}");

        HttpResponse<String> checked = post(project + "/github-app/check");

        assertThat(checked.body()).contains("is not installed yet.");
        assertThat(post("/projects/999/github-app/check").statusCode()).isEqualTo(404);
    }

    @Test
    void aCheckThatCannotReachGitHubChangesNothing() throws Exception {
        createApp();
        GITHUB.respond("/orgs/octocat/installation", 502, Map.of(), "{}");

        assertThat(post(project + "/github-app/check").body()).contains("is installed.");
    }

    // --- Acting as the app ---

    @Test
    void aProjectCanSwitchToTheAppOnceItCanSeeEveryRepo() throws Exception {
        createApp();

        HttpResponse<String> switched = post(project + "/identity", "identity", "app");

        assertThat(switched.statusCode()).isEqualTo(200);
        assertThat(switched.body()).contains("This project acts as <strong>" + BOT + "</strong>.");
        assertThat(GITHUB.requests()).anyMatch(request -> request.path().equals(REPO)
                && ("Bearer " + INSTALL_TOKEN).equals(request.authorization()));
    }

    @Test
    void switchingIsRefusedWhenTheAppIsNotInstalledOrCannotSeeARepo() throws Exception {
        createApp();
        jdbc.sql("update github_app set installation_id = null").update();
        assertThat(post(project + "/identity", "identity", "app").body()).contains(BOT + " is not installed on octocat yet.");

        jdbc.sql("update github_app set installation_id = 98765").update();
        GITHUB.respond(REPO, 404, Map.of(), "{}");
        HttpResponse<String> blind = post(project + "/identity", "identity", "app");
        assertThat(blind.statusCode()).isEqualTo(422);
        assertThat(blind.body()).contains(BOT + " cannot see octocat/Hello-World. Add the repo to the app&#39;s installation on GitHub.");
        assertThat(jdbc.sql("select identity from project").query(String.class).single()).isEqualTo("token");
        assertThat(post("/projects/999/identity", "identity", "app").statusCode()).isEqualTo(404);
    }

    @Test
    void aProjectWithoutReposCannotActAsAnApp() throws Exception {
        long repo = jdbc.sql("select id from repo").query(Long.class).single();
        send(request(project + "/repos/" + repo).DELETE());

        assertThat(post(project + "/identity", "identity", "app").body()).contains("Add a repo first.");
    }

    @Test
    void aRunOfAProjectThatActsAsTheAppUsesTheAppsTokenAndTheBotsName(CapturedOutput output) throws Exception {
        createApp();
        post(project + "/identity", "identity", "app");
        long skill = jdbc.sql("select id from skill").query(Long.class).single();
        GITHUB.requests().clear();

        HttpResponse<String> started = post(project + "/runs", "issue", "#42", "skill", "" + skill);
        awaitRuns();

        assertThat(get(started.uri().getPath()).body())
                .contains("Succeeded")
                .containsSubsequence("<dt>Acted as</dt>", BOT)
                .contains("as " + BOT);
        assertThat(GITHUB.requests()).filteredOn(request -> request.path().startsWith(REPO))
                .isNotEmpty()
                .allMatch(request -> ("Bearer " + INSTALL_TOKEN).equals(request.authorization()));
        assertThat(String.join("\n", DOCKER.calls()))
                .contains("--env GIT_AUTHOR_NAME=" + BOT)
                .contains("--env GIT_AUTHOR_EMAIL=55555+" + BOT + "@users.noreply.github.com")
                .doesNotContain(INSTALL_TOKEN);
        assertThat(output.getAll()).doesNotContain(INSTALL_TOKEN);
    }

    @Test
    void theHourlyTokenIsMadeOnceAndReusedUntilItIsAboutToLapse() throws Exception {
        createApp();
        GITHUB.requests().clear();

        post(project + "/identity", "identity", "app");
        get(project + "/agents");
        post(project + "/identity", "identity", "app");

        assertThat(mints()).isEqualTo(1);

        tokenExpiringIn(60);
        jdbc.sql("update github_app set installation_id = 98765").update();
        assertThat(mints()).isEqualTo(1);
    }

    @Test
    void aTokenAboutToLapseIsReplacedBeforeItIsUsed() throws Exception {
        tokenExpiringIn(3);
        createApp();
        GITHUB.requests().clear();

        post(project + "/identity", "identity", "app");
        post(project + "/identity", "identity", "app");

        assertThat(mints()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void anAppWhoseTokenCannotBeMadeCannotBeSwitchedTo() throws Exception {
        createApp();
        GITHUB.respond("POST", "/app/installations/98765/access_tokens", 401, Map.of(), "{}");

        assertThat(post(project + "/identity", "identity", "app").body()).contains(BOT + " cannot see octocat/Hello-World.");
    }

    @Test
    void aProjectThatStaysOnThePersonalTokenIsUntouchedByTheApp() throws Exception {
        createApp();
        long skill = jdbc.sql("select id from skill").query(Long.class).single();
        GITHUB.requests().clear();

        HttpResponse<String> started = post(project + "/runs", "issue", "#42", "skill", "" + skill);
        awaitRuns();

        assertThat(get(started.uri().getPath()).body()).containsSubsequence("<dt>Acted as</dt>", "you, with your personal token");
        assertThat(GITHUB.requests()).filteredOn(request -> request.path().startsWith(REPO))
                .allMatch(request -> ("Bearer " + TOKEN).equals(request.authorization()));
        assertThat(String.join("\n", DOCKER.calls())).contains("--env GIT_AUTHOR_NAME=Geschäftsführer");
    }

    @Test
    void switchingBackToThePersonalTokenAlwaysWorks() throws Exception {
        createApp();
        post(project + "/identity", "identity", "app");

        HttpResponse<String> back = post(project + "/identity", "identity", "token");

        assertThat(back.body()).contains("This project acts as <strong>you, with your personal token</strong>.");
        assertThat(post(project + "/identity", "identity", "something else").body()).contains("you, with your personal token");
    }

    @Test
    void theBotsOwnCommentsNeverWakeAnAgentEvenWithoutAMarker() throws Exception {
        createApp();
        post(project + "/identity", "identity", "app");
        long skill = jdbc.sql("select id from skill").query(Long.class).single();
        ZonedDateTime t0 = ZonedDateTime.now().plusMinutes(5).truncatedTo(ChronoUnit.SECONDS);
        GITHUB.respond("POST", "/graphql", 200, Map.of(), board(t0.minusHours(1)));
        GITHUB.respond(REPO + "/issues/comments", 200, Map.of(), "[]");
        post(project + "/board", "board", "https://github.com/orgs/octocat/projects/7");
        post(project + "/agents", "name", "Triage", "skill", "" + skill, "kind", "state", "boardColumn", "Ready");
        clock.tick(t0);
        GITHUB.respond(REPO + "/issues/comments", 200, Map.of(), "[{\"id\": 9001,"
                + " \"issue_url\": \"https://api.github.com/repos/octocat/Hello-World/issues/42\", \"author_association\": \"NONE\","
                + " \"created_at\": \"" + t0.plusSeconds(30).toInstant() + "\", \"body\": \"Status: ready\","
                + " \"user\": {\"login\": \"" + BOT + "\"}}]");

        clock.tick(t0.plusMinutes(1));
        clock.tick(t0.plusMinutes(5));

        assertThat(get(project + "/activity").body()).contains("Ignored: Geschäftsführer&#39;s own comment.");
        assertThat(count("run")).isZero();
    }

    // --- Helpers ---

    /** Starts creating the app and answers the state GitHub is expected to hand back. */
    private String startCreating() {
        Matcher state = Pattern.compile("state=([0-9a-f]{32})").matcher(post(project + "/github-app", "owner", "octocat").body());
        assertThat(state.find()).isTrue();
        return state.group(1);
    }

    /** Creates and installs the app, as clicking through the flow would. */
    private void createApp() throws Exception {
        String state = startCreating();
        visit("/github-app/created?code=abc123&state=" + state);
        visit("/github-app/installed?state=" + state);
    }

    private HttpResponse<String> visit(String path) throws Exception {
        return browser.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private long mints() {
        return GITHUB.requests().stream().filter(request -> request.path().endsWith("/access_tokens")).count();
    }

    private static void tokenExpiringIn(int minutes) {
        GITHUB.respond("POST", "/app/installations/98765/access_tokens", 201, Map.of(), "{\"token\": \"" + INSTALL_TOKEN
                + "\", \"expires_at\": \"" + Instant.now().plus(minutes, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS) + "\"}");
    }

    private static String created(String owner) {
        return "{\"id\": 1234567, \"slug\": \"geschaeftsfuehrer-octocat\", \"html_url\": \"https://github.example/apps/geschaeftsfuehrer-octocat\","
                + " \"owner\": {\"login\": \"" + owner + "\"}, \"pem\": \"" + pem.replace("\n", "\\n") + "\"}";
    }

    private static String board(ZonedDateTime since) {
        return "{\"data\": {\"organization\": {\"projectV2\": {\"id\": \"PVT_board7\", \"field\": {\"id\": \"PVTSSF_status\","
                + " \"options\": [{\"id\": \"opt_ready\", \"name\": \"Ready\"}]}, \"items\": {\"pageInfo\": {\"hasNextPage\": false},"
                + " \"nodes\": [{\"id\": \"item-42\", \"content\": {\"__typename\": \"Issue\", \"number\": 42,"
                + " \"repository\": {\"nameWithOwner\": \"octocat/Hello-World\"}}, \"fieldValueByName\": {\"name\": \"Ready\","
                + " \"updatedAt\": \"" + since.toInstant() + "\"}}]}}}}}";
    }
}
