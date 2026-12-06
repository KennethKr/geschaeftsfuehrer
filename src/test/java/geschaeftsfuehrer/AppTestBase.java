package geschaeftsfuehrer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import geschaeftsfuehrer.agent.BoardWatcher;
import geschaeftsfuehrer.github.GitHubStub;
import geschaeftsfuehrer.run.TestColima;
import geschaeftsfuehrer.run.TestDocker;
import geschaeftsfuehrer.run.TestSupabase;
import geschaeftsfuehrer.run.TestGit;

/**
 * Drives the whole app over real HTTP, with a stub standing in for GitHub.
 * Subclasses share one running app, so each test starts from a clean slate.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
public abstract class AppTestBase {

    static final String TOKEN = "ghp_test-token-never-logged";
    static final String CLAUDE_TOKEN = "sk-ant-oat01-test-never-logged";
    static final Path TEMP = newTempDir();
    static final Path DATA_DIR = TEMP.resolve("data");
    static final GitHubStub GITHUB = new GitHubStub();
    static final TestDocker DOCKER = new TestDocker(TEMP.resolve("docker"));
    static final TestColima COLIMA = new TestColima(TEMP.resolve("colima"));
    static final TestSupabase SUPABASE = new TestSupabase(TEMP.resolve("supabase-cli"));
    /** Stands in for GitHub's git side. Its default branch matches the recorded repo answer. */
    static final Path GIT_REMOTE = TEMP.resolve("github/octocat/Hello-World.git");
    static final String GIT_URL = TestGit.remote(TEMP.resolve("github"), "octocat", "Hello-World", "master");
    static volatile String token;
    static volatile String claudeToken;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // A directory that does not exist yet: the app has to create it.
        registry.add("geschaeftsfuehrer.data-dir", DATA_DIR::toString);
        registry.add("geschaeftsfuehrer.github.api-url", GITHUB::url);
        registry.add("geschaeftsfuehrer.github.token", () -> token);
        // Never read the developer's real keychain from tests.
        registry.add("geschaeftsfuehrer.github.keychain", () -> "false");
        registry.add("geschaeftsfuehrer.claude.keychain", () -> "false");
        registry.add("geschaeftsfuehrer.claude.token", () -> claudeToken);
        registry.add("geschaeftsfuehrer.github.git-url", () -> GIT_URL);
        // Never start a real container from tests.
        registry.add("geschaeftsfuehrer.docker.command", DOCKER::command);
        // Never start a real VM from tests.
        registry.add("geschaeftsfuehrer.colima.command", COLIMA::command);
        registry.add("geschaeftsfuehrer.supabase.command", SUPABASE::command);
        registry.add("geschaeftsfuehrer.runs.max-duration", () -> "30s");
        registry.add("geschaeftsfuehrer.runs.max-silence", () -> "2s");
        registry.add("geschaeftsfuehrer.runs.phone-boot", () -> "1s");
        registry.add("geschaeftsfuehrer.github.web-url", () -> "https://github.example");
        // Tests move time themselves by calling the agent clock.
        registry.add("geschaeftsfuehrer.agents.clock", () -> "false");
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    BoardWatcher watcher;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

    @BeforeEach
    void cleanSlate() {
        for (String table : List.of("setting", "session", "github_app", "issue_wake", "issue_hops", "event", "board_item", "agent_rule", "run_filed_issue", "run", "agent", "project_repo", "repo", "project", "skill")) {
            jdbc.sql("delete from " + table).update();
        }
        GITHUB.reset();
        GITHUB.respondWithFixture("/repos/octocat/Hello-World", "repo-found.json");
        token = TOKEN;
        claudeToken = CLAUDE_TOKEN;
        DOCKER.reset();
        COLIMA.reset();
        SUPABASE.reset();
        // With nothing left to watch, a look forgets what the last test's boards had wrong with them.
        watcher.look(java.time.Instant.now());
    }

    /** Puts a branch with an Android app on the test remote. */
    static void androidBranch(String branch) throws IOException {
        Path work = TEMP.resolve("work-" + branch + "-" + System.nanoTime());
        TestGit.git(TEMP, "clone", "--quiet", GIT_REMOTE.toString(), work.toString());
        TestGit.git(work, "checkout", "--quiet", "-b", branch);
        Path manifest = work.resolve("app/android/app/src/main/AndroidManifest.xml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, "<manifest/>\n");
        TestGit.commit(work, "Add an Android app");
        TestGit.git(work, "push", "--quiet", "--force", "origin", branch);
    }

    /** Waits until no run is in progress. */
    void awaitRuns() throws InterruptedException {
        eventually(() -> org.assertj.core.api.Assertions.assertThat(count("run where status = 'running'")).isZero());
    }

    /** Retries an assertion for a few seconds: for things that settle just after a run ends. */
    void eventually(Runnable assertion) throws InterruptedException {
        AssertionError last = null;
        for (int i = 0; i < 400; i++) {
            try {
                assertion.run();
                return;
            } catch (AssertionError e) {
                last = e;
                Thread.sleep(25);
            }
        }
        throw last;
    }

    int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }

    HttpResponse<String> get(String path) {
        return send(request(path));
    }

    /** Posts a form; {@code fields} are name, value, name, value, ... */
    HttpResponse<String> post(String path, String... fields) {
        return send(form(path, fields));
    }

    HttpRequest.Builder form(String path, String... fields) {
        List<String> pairs = new ArrayList<>();
        for (int i = 0; i < fields.length; i += 2) {
            pairs.add(fields[i] + "=" + URLEncoder.encode(fields[i + 1], StandardCharsets.UTF_8));
        }
        return request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(String.join("&", pairs)));
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Path newTempDir() {
        try {
            return Files.createTempDirectory("geschaeftsfuehrer-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
