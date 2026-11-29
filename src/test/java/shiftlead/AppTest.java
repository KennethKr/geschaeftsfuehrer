package shiftlead;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import shiftlead.github.GitHubStub;

/** Drives the whole app over real HTTP, with a stub standing in for GitHub. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class AppTest {

    static final String TOKEN = "ghp_test-token-never-logged";
    static final Path DATA_DIR = newTempDir().resolve("data");
    static final GitHubStub GITHUB = new GitHubStub();
    static volatile String token;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // A directory that does not exist yet: the app has to create it.
        registry.add("shiftlead.data-dir", DATA_DIR::toString);
        registry.add("shiftlead.github.api-url", GITHUB::url);
        registry.add("shiftlead.github.token", () -> token);
        // Never read the developer's real keychain from tests.
        registry.add("shiftlead.github.keychain", () -> "false");
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

    @BeforeEach
    void cleanSlate() {
        jdbc.sql("delete from project_repo").update();
        jdbc.sql("delete from repo").update();
        jdbc.sql("delete from project").update();
        GITHUB.reset();
        GITHUB.respondWithFixture("/repos/octocat/Hello-World", "repo-found.json");
        token = TOKEN;
    }

    // --- Skeleton ---

    @Test
    void stateLivesInOneSqliteFileUnderTheDataDir() {
        assertThat(Files.isRegularFile(DATA_DIR.resolve("shiftlead.db"))).isTrue();
    }

    @Test
    void foreignKeysAreEnforced() {
        assertThat(jdbc.sql("pragma foreign_keys").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void serverIsNotReachableFromTheNetwork() throws Exception {
        List<InetAddress> external = Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .flatMap(NetworkInterface::inetAddresses)
                .filter(address -> !address.isLoopbackAddress())
                .toList();

        assertThat(canConnect(InetAddress.getLoopbackAddress())).isTrue();
        assertThat(external).noneMatch(this::canConnect);
    }

    @Test
    void htmxIsServedByTheAppItselfNotACdn() {
        java.util.regex.Matcher script = java.util.regex.Pattern.compile("<script src=\"([^\"]+)\"").matcher(get("/").body());

        assertThat(script.find()).isTrue();
        assertThat(script.group(1)).startsWith("/");
        assertThat(get(script.group(1)).statusCode()).isEqualTo(200);
        assertThat(get(script.group(1)).body()).contains("htmx");
    }

    // --- Projects ---

    @Test
    void homePageStartsEmpty() {
        HttpResponse<String> home = get("/");

        assertThat(home.statusCode()).isEqualTo(200);
        assertThat(home.body()).contains("Shiftlead").contains("No projects yet");
    }

    @Test
    void pastingARepoCreatesAProjectNamedAfterItWithTheRepoLinked(CapturedOutput output) {
        HttpResponse<String> created = post("/projects", "repo", "https://github.com/octocat/Hello-World");

        assertThat(created.statusCode()).isEqualTo(200);
        assertThat(created.uri().getPath()).matches("/projects/\\d+");
        assertThat(GITHUB.requests())
                .containsExactly(new GitHubStub.Request("/repos/octocat/Hello-World", "Bearer " + TOKEN));
        assertThat(created.body())
                .contains("<h1>octocat/Hello-World</h1>")
                .contains("href=\"https://github.com/octocat/Hello-World\"")
                .contains(">public<")
                .doesNotContain("No repos yet");
        assertThat(get("/").body())
                .contains("href=\"" + created.uri().getPath() + "\"")
                .contains(">octocat/Hello-World<")
                .doesNotContain("No projects yet");
        assertThat(output.getAll()).doesNotContain(TOKEN);
    }

    @Test
    void pastingTheSameRepoAgainOpensTheSameProject() {
        String first = createProject();

        HttpResponse<String> again = post("/projects", "repo", "octocat/Hello-World");

        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(again.uri().getPath()).isEqualTo(first);
        assertThat(count("project")).isEqualTo(1);
        assertThat(count("project_repo")).isEqualTo(1);
    }

    @Test
    void noProjectIsCreatedForARepoGitHubCannotShow() {
        HttpResponse<String> created = post("/projects", "repo", "octocat/secret");

        assertThat(created.statusCode()).isEqualTo(422);
        assertThat(created.body()).contains("not found, or the token has no access").contains("No projects yet");
        assertThat(count("project")).isZero();
    }

    @Test
    void noProjectIsCreatedWithoutAToken() {
        token = "";

        HttpResponse<String> created = post("/projects", "repo", "octocat/Hello-World");

        assertThat(created.statusCode()).isEqualTo(422);
        assertThat(created.body()).contains("No GitHub token").contains("No projects yet");
    }

    @Test
    void somethingThatIsNotARepoCreatesNothingAndDoesNotCallGitHub() {
        HttpResponse<String> created = post("/projects", "repo", "https://gitlab.com/octocat/Hello-World");

        assertThat(created.statusCode()).isEqualTo(422);
        assertThat(created.body()).contains("owner/name").contains("No projects yet");
        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void aProjectCanBeRenamed() {
        String project = createProject();

        HttpResponse<String> renamed = post(project + "/name", "name", "  Web shop ");

        assertThat(renamed.statusCode()).isEqualTo(200);
        assertThat(renamed.uri().getPath()).isEqualTo(project);
        assertThat(renamed.body()).contains("<h1>Web shop</h1>").contains("value=\"Web shop\"");
        assertThat(get("/").body()).contains(">Web shop<").doesNotContain(">octocat/Hello-World<");
    }

    @Test
    void afterARenameTheSameRepoCanStartASecondProjectSharingOneRepoRow() {
        String first = createProject();
        post(first + "/name", "name", "Web shop");

        String second = createProject();

        assertThat(second).isNotEqualTo(first);
        assertThat(count("repo")).isEqualTo(1);
        assertThat(count("project_repo")).isEqualTo(2);
    }

    @Test
    void aProjectNeedsAName() {
        String project = createProject();

        HttpResponse<String> blank = post(project + "/name", "name", "   ");

        assertThat(blank.statusCode()).isEqualTo(422);
        assertThat(blank.body()).contains("needs a name").contains("<h1>octocat/Hello-World</h1>");
    }

    @Test
    void aProjectNameCanOnlyBeUsedOnce() {
        String first = createProject();
        post(first + "/name", "name", "Web shop");
        String second = createProject();

        HttpResponse<String> taken = post(second + "/name", "name", "Web shop");

        assertThat(taken.statusCode()).isEqualTo(422);
        assertThat(taken.body()).contains("already a project called").contains("<h1>octocat/Hello-World</h1>");
    }

    @Test
    void renamingAProjectToItsOwnNameIsFine() {
        String project = createProject();

        assertThat(post(project + "/name", "name", "octocat/Hello-World").statusCode()).isEqualTo(200);
    }

    @Test
    void projectNamesAreEscapedOnThePage() {
        post(createProject() + "/name", "name", "<script>alert(1)</script>");

        assertThat(get("/").body()).doesNotContain("<script>alert(1)</script>").contains("&lt;script&gt;");
    }

    @Test
    void anUnknownProjectIsNotFound() {
        assertThat(get("/projects/999").statusCode()).isEqualTo(404);
        assertThat(post("/projects/999/repos", "repo", "octocat/Hello-World").statusCode()).isEqualTo(404);
        assertThat(post("/projects/999/name", "name", "Ghost").statusCode()).isEqualTo(404);
        assertThat(send(request("/projects/999/repos/1").DELETE()).statusCode()).isEqualTo(404);
    }

    // --- Repos ---

    @Test
    void aProjectCanHaveMoreRepos() {
        String project = createProject();
        stubRepo("Spoon-Knife", 1300192);

        HttpResponse<String> added = post(project + "/repos", "repo", "octocat/Spoon-Knife");

        assertThat(added.statusCode()).isEqualTo(200);
        assertThat(get(project).body())
                .contains("href=\"https://github.com/octocat/Hello-World\"")
                .contains("href=\"https://github.com/octocat/Spoon-Knife\"");
    }

    @Test
    void addingTheSameRepoTwiceListsItOnce() {
        String project = createProject();

        post(project + "/repos", "repo", "octocat/Hello-World");

        assertThat(get(project).body().split("href=\"https://github.com/octocat/Hello-World\"", -1)).hasSize(2);
    }

    @Test
    void aRenamedRepoKeepsItsRowAndShowsTheNewName() {
        String project = createProject();
        stubRepo("Hello-Moon", 1296269);

        post(project + "/repos", "repo", "octocat/Hello-Moon");

        assertThat(jdbc.sql("select name from repo").query(String.class).list()).containsExactly("Hello-Moon");
        assertThat(get(project).body())
                .contains("href=\"https://github.com/octocat/Hello-Moon\"")
                .doesNotContain("href=\"https://github.com/octocat/Hello-World\"");
    }

    @Test
    void aPrivateRepoIsMarkedPrivate() {
        GITHUB.respond("/repos/octocat/Hello-World", 200, java.util.Map.of(),
                GitHubStub.fixture("repo-found.json").replace("\"private\": false", "\"private\": true"));

        assertThat(get(createProject()).body()).contains(">private<").doesNotContain(">public<");
    }

    @Test
    void aRepoGitHubCannotShowIsNotAdded() {
        String project = createProject();

        HttpResponse<String> added = post(project + "/repos", "repo", "octocat/secret");

        assertThat(added.statusCode()).isEqualTo(422);
        assertThat(added.body()).contains("not found, or the token has no access");
        assertThat(count("project_repo")).isEqualTo(1);
    }

    @Test
    void somethingThatIsNotARepoIsRejectedWithoutCallingGitHub() {
        String project = createProject();
        GITHUB.reset();

        HttpResponse<String> added = post(project + "/repos", "repo", "https://gitlab.com/octocat/Hello-World");

        assertThat(added.statusCode()).isEqualTo(422);
        assertThat(added.body()).contains("owner/name");
        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void addingARepoOverHtmxReturnsOnlyTheRepoList() {
        String project = createProject();
        stubRepo("Spoon-Knife", 1300192);

        HttpResponse<String> added = send(form(project + "/repos", "repo", "octocat/Spoon-Knife").header("HX-Request", "true"));

        assertThat(added.body()).contains("octocat/Spoon-Knife").doesNotContain("<html").doesNotContain("<h1");
    }

    @Test
    void removingARepoUnlinksItButKeepsTheRepo() {
        String project = createProject();
        long repoId = jdbc.sql("select id from repo").query(Long.class).single();

        HttpResponse<String> removed = send(request(project + "/repos/" + repoId).DELETE());

        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(removed.body()).contains("No repos yet").doesNotContain("<html");
        assertThat(get(project).body()).contains("No repos yet");
        assertThat(count("repo")).isEqualTo(1);
    }

    // --- Live repo status ---

    @Test
    void repoRowsLoadTheirLiveStatusSeparately() {
        String project = createProject();
        long repoId = jdbc.sql("select id from repo").query(Long.class).single();
        GITHUB.reset();

        assertThat(get(project).body()).contains("hx-get=\"/repos/" + repoId + "/status\"");
        assertThat(GITHUB.requests()).isEmpty();
    }

    @Test
    void statusShowsOpenIssuesWhenGitHubAnswers() {
        long repoId = addHelloWorld();

        HttpResponse<String> status = get("/repos/" + repoId + "/status");

        assertThat(status.statusCode()).isEqualTo(200);
        assertThat(status.body()).contains("7597 open").contains("class=\"status ok\"").doesNotContain("<html");
    }

    @Test
    void statusSaysHowToStoreATokenWhenThereIsNone() {
        long repoId = addHelloWorld();
        token = "";

        assertThat(get("/repos/" + repoId + "/status").body())
                .contains("class=\"status problem\"")
                .contains("No GitHub token")
                .contains("security add-generic-password");
    }

    @Test
    void theTokenIsReadOnEveryRequestSoRotatingItNeedsNoRestart() {
        long repoId = addHelloWorld();
        token = "ghp_rotated";
        GITHUB.reset();
        GITHUB.respondWithFixture("/repos/octocat/Hello-World", "repo-found.json");

        get("/repos/" + repoId + "/status");

        assertThat(GITHUB.requests()).extracting(GitHubStub.Request::authorization).containsExactly("Bearer ghp_rotated");
    }

    @Test
    void statusExplainsEachWayGitHubCanFail() {
        long repoId = addHelloWorld();
        String status = "/repos/" + repoId + "/status";

        GITHUB.respond("/repos/octocat/Hello-World", 401, java.util.Map.of(), "{}");
        assertThat(get(status).body()).contains("rejected the token").contains("class=\"status problem\"");

        GITHUB.respond("/repos/octocat/Hello-World", 404, java.util.Map.of(), "{}");
        assertThat(get(status).body()).contains("not found, or the token has no access").contains("class=\"status problem\"");

        GITHUB.respond("/repos/octocat/Hello-World", 429, java.util.Map.of(), "{}");
        assertThat(get(status).body()).contains("rate limit").contains("class=\"status problem\"");

        GITHUB.respond("/repos/octocat/Hello-World", 500, java.util.Map.of(), "{}");
        assertThat(get(status).body()).contains("Could not reach GitHub").contains("class=\"status problem\"");
    }

    @Test
    void statusOfAnUnknownRepoIsNotFound() {
        assertThat(get("/repos/999/status").statusCode()).isEqualTo(404);
    }

    // --- Protection against other pages in the browser ---

    @Test
    void requestsForAnotherHostAreRefused() throws Exception {
        assertThat(statusLineFor("Host: evil.example")).contains(" 403");
        assertThat(statusLineFor("Host: 127.0.0.1:" + (port + 1))).contains(" 403");
        assertThat(statusLineFor("Host: 127.0.0.1:" + port)).contains(" 200");
        assertThat(statusLineFor("Host: localhost:" + port)).contains(" 200");
    }

    @Test
    void formPostsFromAnotherOriginAreRefused() {
        HttpResponse<String> foreign = send(form("/projects", "repo", "octocat/Hello-World").header("Origin", "https://evil.example"));
        HttpResponse<String> sandboxed = send(form("/projects", "repo", "octocat/Hello-World").header("Origin", "null"));

        assertThat(foreign.statusCode()).isEqualTo(403);
        assertThat(sandboxed.statusCode()).isEqualTo(403);
        assertThat(get("/").body()).contains("No projects yet");
    }

    @Test
    void formPostsFromTheAppsOwnOriginAreAccepted() {
        HttpResponse<String> own = send(form("/projects", "repo", "octocat/Hello-World").header("Origin", "http://127.0.0.1:" + port));

        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(get("/").body()).contains(">octocat/Hello-World<");
    }

    // --- Helpers ---

    /** Creates the project for octocat/Hello-World and returns its path. */
    private String createProject() {
        return post("/projects", "repo", "octocat/Hello-World").uri().getPath();
    }

    private long addHelloWorld() {
        createProject();
        return jdbc.sql("select id from repo").query(Long.class).single();
    }

    private void stubRepo(String name, long githubId) {
        GITHUB.respond("/repos/octocat/" + name, 200, java.util.Map.of(), GitHubStub.fixture("repo-found.json")
                .replace("Hello-World", name)
                .replace("1296269", Long.toString(githubId)));
    }

    private int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    private HttpResponse<String> get(String path) {
        return send(request(path));
    }

    private HttpResponse<String> post(String path, String field, String value) {
        return send(form(path, field, value));
    }

    private HttpRequest.Builder form(String path, String field, String value) {
        return request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(field + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The JDK client will not let us forge a Host header, so speak HTTP by hand. */
    private String statusLineFor(String hostHeader) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.getOutputStream().write(("GET / HTTP/1.1\r\n" + hostHeader + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }

    private boolean canConnect(InetAddress address) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static Path newTempDir() {
        try {
            return Files.createTempDirectory("shiftlead-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
