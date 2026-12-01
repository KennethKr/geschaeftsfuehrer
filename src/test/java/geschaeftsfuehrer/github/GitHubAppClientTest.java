package geschaeftsfuehrer.github;

import static geschaeftsfuehrer.github.GitHubResult.failed;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import geschaeftsfuehrer.github.GitHubAppClient.CreatedApp;
import geschaeftsfuehrer.github.GitHubAppClient.InstallationToken;
import geschaeftsfuehrer.github.GitHubResult.Failure;
import geschaeftsfuehrer.github.GitHubResult.Ok;
import geschaeftsfuehrer.secrets.AppKey;
import geschaeftsfuehrer.secrets.AppKeyTest;

class GitHubAppClientTest {

    static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    static final String CREATED = """
            {"id": 1234567, "slug": "geschaeftsfuehrer-acme", "html_url": "https://github.com/apps/geschaeftsfuehrer-acme",
             "owner": {"login": "acme", "type": "Organization"}, "pem": "-----BEGIN RSA PRIVATE KEY-----\\nabc\\n-----END RSA PRIVATE KEY-----\\n",
             "webhook_secret": null, "client_id": "Iv1.x", "client_secret": "shh"}""";

    static String pem;

    final GitHubStub github = new GitHubStub();
    final GitHubAppClient client = new GitHubAppClient(github.url());

    @BeforeAll
    static void key() throws Exception {
        AppKeyTest.generateAKey();
        pem = AppKeyTest.githubPem();
    }

    @AfterEach
    void stop() {
        github.close();
    }

    @Test
    void turnsTheCodeFromGitHubIntoTheAppAndItsKey() {
        github.respond("POST", "/app-manifests/abc123/conversions", 201, Map.of(), CREATED);

        assertThat(client.convert("abc123")).isEqualTo(new Ok<>(new CreatedApp(1234567, "geschaeftsfuehrer-acme",
                "-----BEGIN RSA PRIVATE KEY-----\nabc\n-----END RSA PRIVATE KEY-----\n",
                "https://github.com/apps/geschaeftsfuehrer-acme", "acme")));
        assertThat(github.requests()).containsExactly(new GitHubStub.Request("POST", "/app-manifests/abc123/conversions", null, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "../../user", "a b", "a/b", "a?b=c"})
    void aCodeThatCouldSteerTheRequestElsewhereIsRefusedWithoutCallingGitHub(String code) {
        assertThat(client.convert(code)).isEqualTo(failed(Failure.REFUSED));
        assertThat(github.requests()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"id\": 1234567,", "\"slug\": \"geschaeftsfuehrer-acme\",", "\"html_url\": \"https://github.com/apps/geschaeftsfuehrer-acme\",",
            "\"login\": \"acme\", ", "\"pem\": \"-----BEGIN RSA PRIVATE KEY-----\\\\nabc\\\\n-----END RSA PRIVATE KEY-----\\\\n\","})
    void aCreatedAppMissingAnythingWeNeedIsUnreachable(String field) {
        String incomplete = CREATED.replaceFirst(java.util.regex.Pattern.quote(field.replace("\\\\", "\\")), "");
        assertThat(incomplete).isNotEqualTo(CREATED);
        github.respond("POST", "/app-manifests/abc123/conversions", 201, Map.of(), incomplete);

        assertThat(client.convert("abc123")).isEqualTo(failed(Failure.UNREACHABLE));
    }

    @Test
    void aUsedOrExpiredCodeIsNotFound() {
        assertThat(client.convert("used")).isEqualTo(failed(Failure.NOT_FOUND));
    }

    @Test
    void theAppsKeyNeverShowsWhenTheAppIsPrinted() {
        assertThat(new CreatedApp(1, "geschaeftsfuehrer-acme", "SECRET-KEY", "u", "acme").toString())
                .isEqualTo("CreatedApp[geschaeftsfuehrer-acme]");
        assertThat(new InstallationToken("ghs_SECRET", NOW).toString()).doesNotContain("ghs_SECRET");
    }

    @Test
    void findsTheInstallationOnAnOrganisationSigningAsTheApp() {
        github.respond("/orgs/acme/installation", 200, Map.of(), "{\"id\": 98765, \"account\": {\"login\": \"acme\"}}");

        assertThat(client.installation(1234567, pem, "acme", NOW)).isEqualTo(new Ok<>(Optional.of(98765L)));
        assertThat(github.requests().get(0).authorization()).isEqualTo("Bearer " + AppKey.jwt(1234567, pem, NOW));
    }

    @Test
    void anAppThatIsNotInstalledThereHasNoInstallation() {
        assertThat(client.installation(1234567, pem, "acme", NOW)).isEqualTo(new Ok<>(Optional.empty()));
    }

    @Test
    void aSignatureGitHubRejectsFailsTheLookup() {
        github.respond("/orgs/acme/installation", 401, Map.of(), "{}");

        assertThat(client.installation(1234567, pem, "acme", NOW)).isEqualTo(failed(Failure.UNAUTHORISED));
    }

    @Test
    void exchangesTheSignatureForATokenThatLastsAnHour() {
        github.respond("POST", "/app/installations/98765/access_tokens", 201, Map.of(),
                "{\"token\": \"ghs_installation\", \"expires_at\": \"2026-11-30T13:00:00Z\", \"permissions\": {}}");

        assertThat(client.token(1234567, pem, 98765, NOW))
                .isEqualTo(new Ok<>(new InstallationToken("ghs_installation", Instant.parse("2026-11-30T13:00:00Z"))));
        GitHubStub.Request sent = github.requests().get(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.authorization()).isEqualTo("Bearer " + AppKey.jwt(1234567, pem, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"expires_at\": \"2026-11-30T13:00:00Z\"}", "{\"token\": \"t\"}",
            "{\"token\": \"t\", \"expires_at\": \"in an hour\"}", "{\"token\": 7, \"expires_at\": \"2026-11-30T13:00:00Z\"}"})
    void aTokenAnswerThatIsNotShapedLikeGitHubsIsUnreachable(String answer) {
        github.respond("POST", "/app/installations/98765/access_tokens", 201, Map.of(), answer);

        assertThat(client.token(1234567, pem, 98765, NOW)).isEqualTo(failed(Failure.UNREACHABLE));
    }

    @ParameterizedTest
    @CsvSource({"401, UNAUTHORISED", "403, UNAUTHORISED", "404, NOT_FOUND", "422, REFUSED", "429, RATE_LIMITED", "500, UNREACHABLE"})
    void eachStatusBecomesItsFailure(int status, Failure failure) {
        github.respond("POST", "/app/installations/98765/access_tokens", status, Map.of(), "{}");

        assertThat(client.token(1234567, pem, 98765, NOW)).isEqualTo(failed(failure));
    }

    @Test
    void aClosedPortIsUnreachable() {
        github.close();

        assertThat(client.botId("geschaeftsfuehrer-acme")).isEqualTo(failed(Failure.UNREACHABLE));
    }

    @Test
    void findsTheBotAccountBehindTheApp() {
        github.respond("/users/geschaeftsfuehrer-acme%5Bbot%5D", 200, Map.of(), "{\"id\": 55555, \"login\": \"geschaeftsfuehrer-acme[bot]\", \"type\": \"Bot\"}");

        assertThat(client.botId("geschaeftsfuehrer-acme")).isEqualTo(new Ok<>(55555L));
        assertThat(github.requests().get(0).authorization()).isNull();
    }

    @Test
    void aBotAnswerWithoutAnIdIsUnreachable() {
        github.respond("/users/geschaeftsfuehrer-acme%5Bbot%5D", 200, Map.of(), "{\"login\": \"geschaeftsfuehrer-acme[bot]\"}");

        assertThat(client.botId("geschaeftsfuehrer-acme")).isEqualTo(failed(Failure.UNREACHABLE));
    }
}
