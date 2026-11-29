package shiftlead.github;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** GitHub's REST API, authenticated with one token. */
@Component
public class RestGitHubClient implements GitHubClient {

    private final RestClient http;
    private final TokenSource tokens;

    public RestGitHubClient(@Value("${shiftlead.github.api-url}") String apiUrl, TokenSource tokens) {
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
        this.tokens = tokens;
    }

    @Override
    public RepoLookup getRepo(RepoRef ref) {
        Optional<String> token = tokens.token();
        if (token.isEmpty()) {
            return new RepoLookup.NoToken();
        }
        try {
            return http.get()
                    .uri("/repos/{owner}/{name}", ref.owner(), ref.name())
                    .headers(headers -> headers.setBearerAuth(token.get()))
                    .exchange((request, response) -> lookup(response));
        } catch (RestClientException | HttpMessageConversionException e) {
            return new RepoLookup.Unreachable();
        }
    }

    private static RepoLookup lookup(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws java.io.IOException {
        int status = response.getStatusCode().value();
        if (status == 200) {
            return Optional.ofNullable(response.bodyTo(RepoJson.class))
                    .flatMap(RepoJson::toRepo)
                    .<RepoLookup>map(RepoLookup.Found::new)
                    .orElseGet(RepoLookup.Unreachable::new);
        }
        if (status == 429 || status == 403 && rateLimitExhausted(response)) {
            return new RepoLookup.RateLimited();
        }
        return switch (status) {
            case 401, 403 -> new RepoLookup.Unauthorised();
            case 404 -> new RepoLookup.NotFound();
            default -> new RepoLookup.Unreachable();
        };
    }

    private static boolean rateLimitExhausted(ClientHttpResponse response) {
        return "0".equals(response.getHeaders().getFirst("x-ratelimit-remaining"));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoJson(
            Long id,
            String name,
            Owner owner,
            @JsonProperty("private") Boolean isPrivate,
            @JsonProperty("open_issues_count") Integer openIssues,
            @JsonProperty("html_url") String htmlUrl) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Owner(String login) {}

        /** Empty when the answer is not shaped like a GitHub repo. */
        Optional<GitHubRepo> toRepo() {
            if (id == null || name == null || owner == null || owner.login() == null
                    || isPrivate == null || openIssues == null || htmlUrl == null) {
                return Optional.empty();
            }
            return Optional.of(new GitHubRepo(id, owner.login(), name, isPrivate, openIssues, htmlUrl));
        }
    }
}
