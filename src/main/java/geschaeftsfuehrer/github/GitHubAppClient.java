package geschaeftsfuehrer.github;

import static geschaeftsfuehrer.github.GitHubResult.failed;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import geschaeftsfuehrer.github.GitHubResult.Failure;
import geschaeftsfuehrer.secrets.AppKey;

/**
 * The calls a GitHub App makes about itself: being created from a manifest, finding where it
 * is installed, and exchanging its signature for a token that lasts an hour.
 */
@Component
public class GitHubAppClient {

    /** An app GitHub has just created. {@code pem} is its private key: store it, never log it. */
    public record CreatedApp(long id, String slug, String pem, String htmlUrl, String owner) {

        @Override
        public String toString() {
            return "CreatedApp[" + slug + "]";
        }
    }

    /** A token for one installation, valid until {@code expiresAt}. */
    public record InstallationToken(String token, Instant expiresAt) {

        @Override
        public String toString() {
            return "InstallationToken[expires " + expiresAt + "]";
        }
    }

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

    private final RestClient http;

    public GitHubAppClient(@Value("${geschaeftsfuehrer.github.api-url}") String apiUrl) {
        this.http = RestClient.builder()
                .baseUrl(apiUrl)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    /** Turns the code GitHub hands back after "Create GitHub App" into the app and its key. Works once per code. */
    public GitHubResult<CreatedApp> convert(String code) {
        if (!code.matches("[A-Za-z0-9_-]{1,200}")) {
            return failed(Failure.REFUSED);
        }
        return call(HttpMethod.POST, "/app-manifests/{code}/conversions", code, null, 201, json -> {
            Object owner = json.get("owner") instanceof Map<?, ?> account ? account.get("login") : null;
            return json.get("id") instanceof Number id && json.get("slug") instanceof String slug
                    && json.get("pem") instanceof String pem && json.get("html_url") instanceof String url
                    && owner instanceof String login
                    ? Optional.of(new CreatedApp(id.longValue(), slug, pem, url, login))
                    : Optional.empty();
        });
    }

    /** The id of the app's installation on an organisation; empty inside when it is not installed there. */
    public GitHubResult<Optional<Long>> installation(long appId, String pem, String organisation, Instant now) {
        GitHubResult<Long> found = call(HttpMethod.GET, "/orgs/{org}/installation", organisation,
                AppKey.jwt(appId, pem, now), 200,
                json -> json.get("id") instanceof Number id ? Optional.of(id.longValue()) : Optional.empty());
        return switch (found) {
            case GitHubResult.Ok<Long> ok -> new GitHubResult.Ok<>(Optional.of(ok.value()));
            case GitHubResult.Failed<Long> missing when missing.failure() == Failure.NOT_FOUND ->
                    new GitHubResult.Ok<>(Optional.empty());
            case GitHubResult.Failed<Long> other -> failed(other.failure());
        };
    }

    /** A token to act as the installation, good for an hour. */
    public GitHubResult<InstallationToken> token(long appId, String pem, long installationId, Instant now) {
        return call(HttpMethod.POST, "/app/installations/{id}/access_tokens", Long.toString(installationId),
                AppKey.jwt(appId, pem, now), 201, json -> {
                    try {
                        return json.get("token") instanceof String token && json.get("expires_at") instanceof String at
                                ? Optional.of(new InstallationToken(token, Instant.parse(at)))
                                : Optional.empty();
                    } catch (DateTimeParseException e) {
                        return Optional.empty();
                    }
                });
    }

    /** The user id behind the app's bot account, which is what makes its commits link to it. */
    public GitHubResult<Long> botId(String slug) {
        return call(HttpMethod.GET, "/users/{login}", slug + "[bot]", null, 200,
                json -> json.get("id") instanceof Number id ? Optional.of(id.longValue()) : Optional.empty());
    }

    private <T> GitHubResult<T> call(HttpMethod method, String path, String variable, String bearer, int expected,
            Function<Map<String, Object>, Optional<T>> convert) {
        try {
            return http.method(method).uri(path, variable)
                    .headers(headers -> {
                        if (bearer != null) {
                            headers.setBearerAuth(bearer);
                        }
                    })
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == expected) {
                            return Optional.ofNullable(response.bodyTo(JSON)).flatMap(convert)
                                    .<GitHubResult<T>>map(GitHubResult.Ok::new)
                                    .orElseGet(() -> failed(Failure.UNREACHABLE));
                        }
                        return failed(switch (status) {
                            case 401, 403 -> Failure.UNAUTHORISED;
                            case 404 -> Failure.NOT_FOUND;
                            case 422 -> Failure.REFUSED;
                            case 429 -> Failure.RATE_LIMITED;
                            default -> Failure.UNREACHABLE;
                        });
                    });
        } catch (RestClientException | HttpMessageConversionException e) {
            return failed(Failure.UNREACHABLE);
        }
    }
}
