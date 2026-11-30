package shiftlead.github;

import static shiftlead.github.GitHubResult.failed;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import shiftlead.github.GitHubResult.Failure;

/** GitHub's REST API, authenticated with one token. */
@Component
public class RestGitHubClient implements GitHubClient {

    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;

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
    public GitHubResult<GitHubRepo> getRepo(RepoRef ref) {
        return call(HttpMethod.GET, repoPath(ref), null, 200, new ParameterizedTypeReference<RepoJson>() {},
                RepoJson::toRepo);
    }

    @Override
    public GitHubResult<Issue> getIssue(RepoRef ref, int number) {
        return call(HttpMethod.GET, repoPath(ref) + "/issues/" + number, null, 200,
                new ParameterizedTypeReference<IssueJson>() {}, IssueJson::toIssue);
    }

    @Override
    public GitHubResult<List<IssueComment>> listComments(RepoRef ref, int number) {
        List<IssueComment> comments = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            GitHubResult<List<IssueComment>> result = call(HttpMethod.GET,
                    repoPath(ref) + "/issues/" + number + "/comments?per_page=" + PAGE_SIZE + "&page=" + page, null,
                    200, new ParameterizedTypeReference<List<CommentJson>>() {}, CommentJson::toComments);
            if (!(result instanceof GitHubResult.Ok<List<IssueComment>> ok)) {
                return result;
            }
            comments.addAll(ok.value());
            if (ok.value().size() < PAGE_SIZE) {
                break;
            }
        }
        return new GitHubResult.Ok<>(List.copyOf(comments));
    }

    @Override
    public GitHubResult<String> createComment(RepoRef ref, int number, String body) {
        return call(HttpMethod.POST, repoPath(ref) + "/issues/" + number + "/comments", Map.of("body", body), 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<String> createPullRequest(RepoRef ref, PullRequestDraft draft) {
        Map<String, String> body = Map.of(
                "title", draft.title(), "head", draft.head(), "base", draft.base(), "body", draft.body());
        return call(HttpMethod.POST, repoPath(ref) + "/pulls", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<Optional<String>> findOpenPullRequest(RepoRef ref, String branch) {
        return call(HttpMethod.GET,
                repoPath(ref) + "/pulls?head=" + ref.owner() + ":" + branch + "&state=open&per_page=1", null, 200,
                new ParameterizedTypeReference<List<CreatedJson>>() {}, CreatedJson::firstUrl);
    }

    @Override
    public GitHubResult<String> createIssue(RepoRef ref, IssueDraft draft) {
        Map<String, Object> body = Map.of("title", draft.title(), "body", draft.body(), "labels", draft.labels());
        return call(HttpMethod.POST, repoPath(ref) + "/issues", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<List<FiledIssue>> listFiled(RepoRef ref, String label) {
        return call(HttpMethod.GET, repoPath(ref) + "/issues?labels=" + label + "&state=all&per_page=" + PAGE_SIZE,
                null, 200, new ParameterizedTypeReference<List<FiledJson>>() {}, FiledJson::toFiled);
    }

    /** Boards are only reachable through GitHub's GraphQL API. */
    @Override
    public GitHubResult<List<String>> boardColumns(BoardRef board) {
        String owner = board.organisation() ? "organization" : "user";
        String query = "query($owner: String!, $number: Int!) { " + owner + "(login: $owner) {"
                + " projectV2(number: $number) { field(name: \"Status\") {"
                + " ... on ProjectV2SingleSelectField { options { name } } } } } }";
        Map<String, Object> body = Map.of("query", query,
                "variables", Map.of("owner", board.owner(), "number", board.number()));
        GitHubResult<Optional<List<String>>> columns = call(HttpMethod.POST, "/graphql", body, 200,
                new ParameterizedTypeReference<BoardJson>() {}, BoardJson::columns);
        return switch (columns) {
            // GraphQL answers 200 even when the board is missing or the token may not see it.
            case GitHubResult.Ok<Optional<List<String>>> ok -> ok.value()
                    .<GitHubResult<List<String>>>map(GitHubResult.Ok::new)
                    .orElseGet(() -> failed(Failure.NOT_FOUND));
            case GitHubResult.Failed<Optional<List<String>>> failed -> failed(failed.failure());
        };
    }

    private static String repoPath(RepoRef ref) {
        return "/repos/" + ref.owner() + "/" + ref.name();
    }

    /** One authenticated call. {@code convert} answers empty when the body is not shaped like GitHub's. */
    private <J, T> GitHubResult<T> call(HttpMethod method, String path, Object body, int expected,
            ParameterizedTypeReference<J> json, Function<J, Optional<T>> convert) {
        Optional<String> token = tokens.token();
        if (token.isEmpty()) {
            return failed(Failure.NO_TOKEN);
        }
        try {
            RestClient.RequestBodySpec request = http.method(method).uri(path)
                    .headers(headers -> headers.setBearerAuth(token.get()));
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).body(body);
            }
            return request.exchange((sent, response) -> result(response, expected, json, convert));
        } catch (RestClientException | HttpMessageConversionException e) {
            return failed(Failure.UNREACHABLE);
        }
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

    private static boolean present(Object... fields) {
        return Stream.of(fields).allMatch(Objects::nonNull);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserJson(String login) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoJson(Long id, String name, UserJson owner, @JsonProperty("private") Boolean isPrivate,
            @JsonProperty("open_issues_count") Integer openIssues, @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("default_branch") String defaultBranch) {

        Optional<GitHubRepo> toRepo() {
            if (!present(id, name, owner, isPrivate, openIssues, htmlUrl, defaultBranch) || owner.login() == null) {
                return Optional.empty();
            }
            return Optional.of(new GitHubRepo(id, owner.login(), name, isPrivate, openIssues, htmlUrl, defaultBranch));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IssueJson(Integer number, String title, String body, UserJson user,
            @JsonProperty("author_association") String authorAssociation, @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("pull_request") Object pullRequest) {

        Optional<Issue> toIssue() {
            if (!present(number, title, user, authorAssociation, htmlUrl) || user.login() == null) {
                return Optional.empty();
            }
            // GitHub sends null for an empty body, and serves pull requests from the issues endpoint too.
            return Optional.of(new Issue(number, title, Objects.requireNonNullElse(body, ""), user.login(),
                    authorAssociation, htmlUrl, pullRequest != null));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CommentJson(UserJson user, @JsonProperty("author_association") String authorAssociation,
            String body, @JsonProperty("created_at") String createdAt) {

        static Optional<List<IssueComment>> toComments(List<CommentJson> page) {
            List<IssueComment> comments = new ArrayList<>();
            for (CommentJson json : page) {
                if (!present(json.user, json.authorAssociation, json.createdAt) || json.user.login() == null) {
                    return Optional.empty();
                }
                comments.add(new IssueComment(json.user.login(), json.authorAssociation,
                        Objects.requireNonNullElse(json.body, ""), json.createdAt));
            }
            return Optional.of(comments);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CreatedJson(@JsonProperty("html_url") String htmlUrl) {

        Optional<String> url() {
            return Optional.ofNullable(htmlUrl);
        }

        /** The first one's URL, if there is a first; empty when one lacks its URL. */
        static Optional<Optional<String>> firstUrl(List<CreatedJson> found) {
            return found.isEmpty() ? Optional.of(Optional.empty()) : found.get(0).url().map(Optional::of);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BoardJson(Data data) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Data(Owner organization, Owner user) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Owner(@JsonProperty("projectV2") Board board) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Board(Field field) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Field(List<Option> options) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Option(String name) {}

        /** Empty inside when GitHub shows no such board; empty outside when an option has no name. */
        Optional<Optional<List<String>>> columns() {
            Owner owner = data == null ? null : data.organization() != null ? data.organization() : data.user();
            if (owner == null || owner.board() == null) {
                return Optional.of(Optional.empty());
            }
            Field status = owner.board().field();
            if (status == null || status.options() == null) {
                return Optional.of(Optional.of(List.of()));
            }
            List<String> names = status.options().stream().map(Option::name).toList();
            return names.contains(null) ? Optional.empty() : Optional.of(Optional.of(names));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FiledJson(String title, String state, @JsonProperty("state_reason") String stateReason,
            @JsonProperty("pull_request") Object pullRequest) {

        static Optional<List<FiledIssue>> toFiled(List<FiledJson> page) {
            List<FiledIssue> filed = new ArrayList<>();
            for (FiledJson json : page) {
                if (!present(json.title, json.state)) {
                    return Optional.empty();
                }
                if (json.pullRequest == null) {
                    filed.add(new FiledIssue(json.title, json.stateReason == null
                            ? json.state
                            : json.state + " as " + json.stateReason.replace('_', ' ')));
                }
            }
            return Optional.of(filed);
        }
    }
}
