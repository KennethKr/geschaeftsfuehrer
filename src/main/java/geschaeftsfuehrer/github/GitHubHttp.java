package geschaeftsfuehrer.github;

import static geschaeftsfuehrer.github.GitHubResult.failed;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import geschaeftsfuehrer.github.GitHubResult.Failure;
import geschaeftsfuehrer.secrets.Credentials;

/**
 * One authenticated HTTP call to GitHub, and what its answer means. Both the REST calls and the
 * GraphQL queries go through here, so a status is read the same way everywhere.
 */
final class GitHubHttp {

    /** How many pages of a list are read before giving up on reaching its end. */
    static final int MAX_PAGES = 20;

    private final RestClient http;
    private final Credentials credentials;

    /**
     * The last answer to a question GitHub tags, so that asking again while nothing has changed
     * costs no request against the rate limit. Shared by every copy of the client.
     *
     * @param path the exact question the answer was to
     */
    private record Remembered(String path, String tag, Object value) {}

    private final Map<String, Remembered> remembered;

    GitHubHttp(String apiUrl, Credentials credentials) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL) // a renamed repo answers with a redirect
                .build();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(10));
        this.http = RestClient.builder()
                .requestFactory(requests)
                .baseUrl(apiUrl)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
        this.credentials = credentials;
        this.remembered = new ConcurrentHashMap<>();
    }

    private GitHubHttp(RestClient http, Credentials credentials, Map<String, Remembered> remembered) {
        this.http = http;
        this.credentials = credentials;
        this.remembered = remembered;
    }

    /** The same connection with other credentials. What is remembered is shared. */
    GitHubHttp as(Credentials other) {
        return new GitHubHttp(http, other, remembered);
    }

    /**
     * One authenticated call, with the token for {@code owner}'s things. {@code convert} answers
     * empty when the body is not shaped like GitHub's.
     */
    <J, T> GitHubResult<T> call(String owner, HttpMethod method, String path, Object body, int expected,
            ParameterizedTypeReference<J> json, Function<J, Optional<T>> convert) {
        return call(owner, method, path, body, expected, json, convert, null);
    }

    /** @param memory what to remember the answer under, or null for a question that is not asked over and over */
    @SuppressWarnings("unchecked") // what is remembered under a name is always an answer to the same kind of question
    <J, T> GitHubResult<T> call(String owner, HttpMethod method, String path, Object body, int expected,
            ParameterizedTypeReference<J> json, Function<J, Optional<T>> convert, String memory) {
        Optional<String> token = credentials.token(owner);
        if (token.isEmpty()) {
            return failed(Failure.NO_TOKEN);
        }
        try {
            RestClient.RequestBodySpec request = http.method(method).uri(path)
                    .headers(headers -> headers.setBearerAuth(token.get()));
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).body(body);
            }
            Remembered known = known(memory, path);
            if (known != null) {
                request.header(HttpHeaders.IF_NONE_MATCH, known.tag());
            }
            return request.exchange((sent, response) -> {
                if (known != null && response.getStatusCode().value() == 304) {
                    return new GitHubResult.Ok<>((T) known.value());
                }
                return remember(memory, path, response.getHeaders().getETag(),
                        result(response, expected, json, convert));
            });
        } catch (RestClientException | HttpMessageConversionException e) {
            return failed(Failure.UNREACHABLE);
        }
    }

    /** The remembered answer to exactly this question, or null. */
    private Remembered known(String memory, String path) {
        Remembered known = memory == null ? null : remembered.get(memory);
        return known != null && known.path().equals(path) ? known : null;
    }

    /** Keeps a good, tagged answer for the next time the question is asked. */
    private <T> GitHubResult<T> remember(String memory, String path, String tag, GitHubResult<T> result) {
        if (memory != null && tag != null && result instanceof GitHubResult.Ok<T> ok) {
            remembered.put(memory, new Remembered(path, tag, ok.value()));
        }
        return result;
    }

    private static <J, T> GitHubResult<T> result(ConvertibleClientHttpResponse response, int expected,
            ParameterizedTypeReference<J> json, Function<J, Optional<T>> convert) throws IOException {
        int status = response.getStatusCode().value();
        if (status == expected) {
            return Optional.ofNullable(response.bodyTo(json))
                    .flatMap(convert)
                    .<GitHubResult<T>>map(GitHubResult.Ok::new)
                    .orElseGet(() -> failed(Failure.UNREACHABLE));
        }
        boolean rateLimited = status == 429
                || status == 403 && "0".equals(response.getHeaders().getFirst("x-ratelimit-remaining"));
        if (rateLimited) {
            return failed(Failure.RATE_LIMITED);
        }
        return failed(switch (status) {
            case 401, 403 -> Failure.UNAUTHORISED;
            case 404 -> Failure.NOT_FOUND;
            case 422 -> Failure.REFUSED;
            default -> Failure.UNREACHABLE;
        });
    }

    static boolean present(Object... fields) {
        return Stream.of(fields).allMatch(Objects::nonNull);
    }
}
