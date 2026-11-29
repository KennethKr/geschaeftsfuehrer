package shiftlead.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RestGitHubClientTest {

    static final RepoRef HELLO = new RepoRef("octocat", "Hello-World");
    static final String PATH = "/repos/octocat/Hello-World";

    final GitHubStub github = new GitHubStub();
    final GitHubClient client = new RestGitHubClient(github.url(), () -> Optional.of("test-token"));

    @AfterEach
    void stop() {
        github.close();
    }

    @Test
    void findsARepoAndSendsTheTokenAsBearer() {
        github.respondWithFixture(PATH, "repo-found.json");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Found(
                new GitHubRepo(1296269, "octocat", "Hello-World", false, 7597, "https://github.com/octocat/Hello-World")));
        assertThat(github.requests()).containsExactly(new GitHubStub.Request(PATH, "Bearer test-token"));
    }

    @Test
    void withoutATokenItDoesNotCallGitHub() {
        GitHubClient tokenless = new RestGitHubClient(github.url(), Optional::empty);

        assertThat(tokenless.getRepo(HELLO)).isEqualTo(new RepoLookup.NoToken());
        assertThat(github.requests()).isEmpty();
    }

    @Test
    void aRejectedTokenIsUnauthorised() {
        github.respond(PATH, 401, Map.of(), "{\"message\":\"Bad credentials\"}");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unauthorised());
    }

    @Test
    void aForbiddenTokenIsUnauthorised() {
        github.respond(PATH, 403, Map.of("x-ratelimit-remaining", "41"), "{\"message\":\"Resource not accessible by personal access token\"}");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unauthorised());
    }

    @Test
    void aMissingOrInvisibleRepoIsNotFound() {
        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.NotFound());
    }

    @Test
    void anExhaustedRateLimitIsRateLimited() {
        github.respond(PATH, 403, Map.of("x-ratelimit-remaining", "0"), "{\"message\":\"API rate limit exceeded\"}");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.RateLimited());
    }

    @Test
    void tooManyRequestsIsRateLimited() {
        github.respond(PATH, 429, Map.of(), "{\"message\":\"You have exceeded a secondary rate limit\"}");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.RateLimited());
    }

    @Test
    void aServerErrorIsUnreachable() {
        github.respond(PATH, 502, Map.of(), "{\"message\":\"Bad Gateway\"}");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unreachable());
    }

    @Test
    void anUnreadableBodyIsUnreachable() {
        github.respond(PATH, 200, Map.of(), "<html>captive portal</html>");

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unreachable());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"id\": 1296269",
            "\"name\": \"Hello-World\"",
            "\"private\": false",
            "\"open_issues_count\": 7597",
            "\"html_url\": \"https://github.com/octocat/Hello-World\"",
            "\"login\": \"octocat\"",
            "\"owner\": \\{[^}]*\\}",
    })
    void anAnswerMissingAnyFieldWeRelyOnIsUnreachable(String field) {
        String key = field.substring(0, field.indexOf(':'));
        String incomplete = GitHubStub.fixture("repo-found.json").replaceFirst(field, key + ": null");
        assertThat(incomplete).isNotEqualTo(GitHubStub.fixture("repo-found.json"));
        github.respond(PATH, 200, Map.of(), incomplete);

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unreachable());
    }

    @Test
    void aClosedPortIsUnreachable() {
        github.close();

        assertThat(client.getRepo(HELLO)).isEqualTo(new RepoLookup.Unreachable());
    }
}
