package geschaeftsfuehrer.github;

import static geschaeftsfuehrer.github.GitHubResult.failed;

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

import org.springframework.beans.factory.annotation.Autowired;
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

import geschaeftsfuehrer.github.GitHubResult.Failure;

/** GitHub's REST API, authenticated with one token. */
@Component
public class RestGitHubClient implements GitHubClient {

    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;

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

    private RestGitHubClient(RestClient http, Credentials credentials, Map<String, Remembered> remembered) {
        this.http = http;
        this.credentials = credentials;
        this.remembered = remembered;
    }

    /** The same client acting with other credentials: an app's, where a project has chosen one. */
    public GitHubClient as(Credentials other) {
        return new RestGitHubClient(http, other, remembered);
    }

    @Autowired
    public RestGitHubClient(@Value("${geschaeftsfuehrer.github.api-url}") String apiUrl, TokenSource tokens) {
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
        this.credentials = owner -> tokens.token();
        this.remembered = new java.util.concurrent.ConcurrentHashMap<>();
    }

    @Override
    public GitHubResult<GitHubRepo> getRepo(RepoRef ref) {
        return call(ref.owner(), HttpMethod.GET, repoPath(ref), null, 200, new ParameterizedTypeReference<RepoJson>() {},
                RepoJson::toRepo);
    }

    @Override
    public GitHubResult<Issue> getIssue(RepoRef ref, int number) {
        return call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues/" + number, null, 200,
                new ParameterizedTypeReference<IssueJson>() {}, IssueJson::toIssue);
    }

    @Override
    public GitHubResult<List<IssueComment>> listComments(RepoRef ref, int number) {
        return pages(page -> call(ref.owner(), HttpMethod.GET,
                repoPath(ref) + "/issues/" + number + "/comments?per_page=" + PAGE_SIZE + "&page=" + page, null,
                200, new ParameterizedTypeReference<List<CommentJson>>() {}, CommentJson::toComments));
    }

    @Override
    public GitHubResult<String> createComment(RepoRef ref, int number, String body) {
        return call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/issues/" + number + "/comments", Map.of("body", body), 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<Long> reactToComment(RepoRef ref, long commentId, String content) {
        return react(ref, "/issues/comments/" + commentId, content);
    }

    @Override
    public GitHubResult<Long> reactToIssue(RepoRef ref, int number, String content) {
        return react(ref, "/issues/" + number, content);
    }

    private GitHubResult<Long> react(RepoRef ref, String to, String content) {
        return call(ref.owner(), HttpMethod.POST, repoPath(ref) + to + "/reactions", Map.of("content", content), 201,
                new ParameterizedTypeReference<ReactionJson>() {}, json -> Optional.ofNullable(json.id()));
    }

    @Override
    public GitHubResult<String> createPullRequest(RepoRef ref, PullRequestDraft draft) {
        Map<String, String> body = Map.of(
                "title", draft.title(), "head", draft.head(), "base", draft.base(), "body", draft.body());
        return call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/pulls", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<Optional<String>> findOpenPullRequest(RepoRef ref, String branch) {
        return call(ref.owner(), HttpMethod.GET,
                repoPath(ref) + "/pulls?head=" + ref.owner() + ":" + branch + "&state=open&per_page=1", null, 200,
                new ParameterizedTypeReference<List<CreatedJson>>() {}, CreatedJson::firstUrl);
    }

    @Override
    public GitHubResult<String> createIssue(RepoRef ref, IssueDraft draft) {
        Map<String, Object> body = Map.of("title", draft.title(), "body", draft.body(), "labels", draft.labels());
        return call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/issues", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<List<FiledIssue>> listFiled(RepoRef ref, String label) {
        return call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues?labels=" + label + "&state=all&per_page=" + PAGE_SIZE,
                null, 200, new ParameterizedTypeReference<List<FiledJson>>() {}, FiledJson::toFiled);
    }

    private static final String BOARD_OWNER = "query($owner: String!, $number: Int!%s) { %s(login: $owner) {"
            + " projectV2(number: $number) { id field(name: \"Status\") {"
            + " ... on ProjectV2SingleSelectField { id options { id name } } }%s } } }";
    private static final String ITEMS = " items(first: 100, after: $after) { pageInfo { hasNextPage endCursor }"
            + " nodes { id content { __typename ... on Issue { number title repository { nameWithOwner } } }"
            + " fieldValueByName(name: \"Status\") {"
            + " ... on ProjectV2ItemFieldSingleSelectValue { name updatedAt } } } }";
    private static final String MOVE = "mutation($board: ID!, $item: ID!, $field: ID!, $option: String!) {"
            + " updateProjectV2ItemFieldValue(input: { projectId: $board, itemId: $item, fieldId: $field,"
            + " value: { singleSelectOptionId: $option } }) { projectV2Item { id } } }";

    /** Boards are only reachable through GitHub's GraphQL API. */
    @Override
    public GitHubResult<List<String>> boardColumns(BoardRef board) {
        return graphql(board.owner(), boardQuery(board, false), boardVariables(board, null), Failure.NOT_FOUND,
                new ParameterizedTypeReference<GraphQlJson<BoardData>>() {},
                data -> data.board().map(json -> json.columns().stream().map(Board.Column::name).toList()));
    }

    @Override
    public GitHubResult<Board> board(BoardRef board) {
        List<Board.Item> items = new ArrayList<>();
        String after = null;
        for (int page = 1; ; page++) {
            GitHubResult<BoardJson> result = graphql(board.owner(), boardQuery(board, true), boardVariables(board, after),
                    Failure.NOT_FOUND, new ParameterizedTypeReference<GraphQlJson<BoardData>>() {}, BoardData::board);
            if (!(result instanceof GitHubResult.Ok<BoardJson> ok)) {
                return failed(((GitHubResult.Failed<BoardJson>) result).failure());
            }
            BoardJson json = ok.value();
            Optional<List<Board.Item>> found = json.issues();
            if (found.isEmpty()) {
                return failed(Failure.UNREACHABLE);
            }
            items.addAll(found.get());
            after = json.nextPage();
            if (after == null || page == MAX_PAGES) {
                return new GitHubResult.Ok<>(new Board(json.id(), json.statusFieldId(), json.columns(),
                        List.copyOf(items)));
            }
        }
    }

    @Override
    public GitHubResult<String> moveItem(BoardRef ref, Board board, String itemId, Board.Column column) {
        Map<String, Object> variables = Map.of("board", board.id(), "item", itemId,
                "field", board.statusFieldId(), "option", column.id());
        return graphql(ref.owner(), MOVE, variables, Failure.UNAUTHORISED,
                new ParameterizedTypeReference<GraphQlJson<MoveData>>() {}, MoveData::itemId);
    }

    @Override
    public GitHubResult<List<RepoComment>> commentsSince(RepoRef ref, String since) {
        // Asked every few seconds and nearly always unchanged, so the first page is remembered.
        return pages(page -> call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues/comments?since=" + since
                        + "&sort=created&direction=asc&per_page=" + PAGE_SIZE + "&page=" + page, null,
                200, new ParameterizedTypeReference<List<RepoCommentJson>>() {}, RepoCommentJson::toComments,
                page == 1 ? "comments " + repoPath(ref) : null));
    }

    /** Reads a REST list page by page until a page comes back short, or the page limit is reached. */
    private static <T> GitHubResult<List<T>> pages(Function<Integer, GitHubResult<List<T>>> fetch) {
        List<T> all = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            GitHubResult<List<T>> result = fetch.apply(page);
            if (!(result instanceof GitHubResult.Ok<List<T>> ok)) {
                return result;
            }
            all.addAll(ok.value());
            if (ok.value().size() < PAGE_SIZE) {
                break;
            }
        }
        return new GitHubResult.Ok<>(List.copyOf(all));
    }

    private static String boardQuery(BoardRef board, boolean withItems) {
        return BOARD_OWNER.formatted(withItems ? ", $after: String" : "",
                board.organisation() ? "organization" : "user", withItems ? ITEMS : "");
    }

    private static Map<String, Object> boardVariables(BoardRef board, String after) {
        Map<String, Object> variables = new java.util.HashMap<>();
        variables.put("owner", board.owner());
        variables.put("number", board.number());
        variables.put("after", after);
        return variables;
    }

    /**
     * One GraphQL call. GraphQL answers 200 even when it refuses, so a missing answer is read from
     * the body: {@code whenRefused} says what that means for this call.
     */
    private <D, T> GitHubResult<T> graphql(String owner, String query, Map<String, Object> variables,
            Failure whenRefused,
            ParameterizedTypeReference<GraphQlJson<D>> json, Function<D, Optional<T>> pick) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("query", query);
        body.put("variables", variables);
        GitHubResult<GraphQlJson<D>> answer = call(owner, HttpMethod.POST, "/graphql", body, 200, json, Optional::of);
        if (!(answer instanceof GitHubResult.Ok<GraphQlJson<D>> ok)) {
            return failed(((GitHubResult.Failed<GraphQlJson<D>>) answer).failure());
        }
        try {
            Optional<T> picked = Optional.ofNullable(ok.value().data()).flatMap(pick);
            return picked.<GitHubResult<T>>map(GitHubResult.Ok::new)
                    .orElseGet(() -> failed(ok.value().rateLimited() ? Failure.RATE_LIMITED : whenRefused));
        } catch (IllegalStateException malformed) {
            return failed(Failure.UNREACHABLE);
        }
    }

    private static String repoPath(RepoRef ref) {
        return "/repos/" + ref.owner() + "/" + ref.name();
    }

    /**
     * One authenticated call, with the token for {@code owner}'s things. {@code convert} answers
     * empty when the body is not shaped like GitHub's.
     */
    private <J, T> GitHubResult<T> call(String owner, HttpMethod method, String path, Object body, int expected,
            ParameterizedTypeReference<J> json, Function<J, Optional<T>> convert) {
        return call(owner, method, path, body, expected, json, convert, null);
    }

    /** @param memory what to remember the answer under, or null for a question that is not asked over and over */
    @SuppressWarnings("unchecked") // what is remembered under a name is always an answer to the same kind of question
    private <J, T> GitHubResult<T> call(String owner, HttpMethod method, String path, Object body, int expected,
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

    private static boolean present(Object... fields) {
        return Stream.of(fields).allMatch(Objects::nonNull);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserJson(String login, String type) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoJson(Long id, String name, UserJson owner, @JsonProperty("private") Boolean isPrivate,
            @JsonProperty("open_issues_count") Integer openIssues, @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("default_branch") String defaultBranch) {

        Optional<GitHubRepo> toRepo() {
            if (!present(id, name, owner, isPrivate, openIssues, htmlUrl, defaultBranch) || owner.login() == null) {
                return Optional.empty();
            }
            return Optional.of(new GitHubRepo(id, owner.login(), name, isPrivate, openIssues, htmlUrl, defaultBranch,
                    "Organization".equals(owner.type())));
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
    private record CommentJson(Long id, UserJson user, @JsonProperty("author_association") String authorAssociation,
            String body, @JsonProperty("created_at") String createdAt) {

        static Optional<List<IssueComment>> toComments(List<CommentJson> page) {
            List<IssueComment> comments = new ArrayList<>();
            for (CommentJson json : page) {
                if (!present(json.user, json.authorAssociation, json.createdAt) || json.user.login() == null) {
                    return Optional.empty();
                }
                comments.add(new IssueComment(json.id == null ? 0 : json.id, json.user.login(), json.authorAssociation,
                        Objects.requireNonNullElse(json.body, ""), json.createdAt));
            }
            return Optional.of(comments);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ReactionJson(Long id) {}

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

    /** The envelope every GraphQL answer comes in. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GraphQlJson<D>(D data, List<ErrorJson> errors) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record ErrorJson(String type) {}

        boolean rateLimited() {
            return errors != null && errors.stream().anyMatch(error -> "RATE_LIMITED".equals(error.type()));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BoardData(BoardOwner organization, BoardOwner user) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record BoardOwner(@JsonProperty("projectV2") BoardJson board) {}

        /** Empty when GitHub shows no such board. */
        Optional<BoardJson> board() {
            BoardOwner owner = organization != null ? organization : user;
            return Optional.ofNullable(owner).map(BoardOwner::board);
        }
    }

    /** A part of a GraphQL answer that is not shaped like GitHub's. */
    private static <T> T required(T value) {
        if (value == null) {
            throw new IllegalStateException("GitHub's answer lacks a field Geschäftsführer relies on");
        }
        return value;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BoardJson(String id, Field field, Items items) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Field(String id, List<Option> options) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Option(String id, String name) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Items(PageInfo pageInfo, List<ItemJson> nodes) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record PageInfo(Boolean hasNextPage, String endCursor) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record ItemJson(String id, Content content, Status fieldValueByName) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Content(@JsonProperty("__typename") String type, Integer number, String title,
                Repository repository) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Repository(String nameWithOwner) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Status(String name, String updatedAt) {}

        String statusFieldId() {
            return field == null ? null : field.id();
        }

        /** The Status field's options in board order; none when the board has no Status field. */
        List<Board.Column> columns() {
            if (field == null || field.options() == null) {
                return List.of();
            }
            return field.options().stream()
                    .map(option -> new Board.Column(option.id(), required(option.name()))).toList();
        }

        /** The issues on this page; empty when an item is not shaped like GitHub's. */
        Optional<List<Board.Item>> issues() {
            if (items == null || items.nodes() == null) {
                return Optional.empty();
            }
            List<Board.Item> issues = new ArrayList<>();
            for (ItemJson item : items.nodes()) {
                Content content = item.content();
                // Anything else is a pull request, a draft, or something the token may not see.
                if (content != null && "Issue".equals(content.type())) {
                    Optional<Board.Item> issue = issue(item, content);
                    if (issue.isEmpty()) {
                        return Optional.empty();
                    }
                    issues.add(issue.get());
                }
            }
            return Optional.of(issues);
        }

        /** Empty when the item is not shaped like GitHub's. */
        private static Optional<Board.Item> issue(ItemJson item, Content content) {
            Optional<RepoRef> repo = Optional.ofNullable(content.repository())
                    .map(Repository::nameWithOwner).flatMap(RepoRef::parse);
            if (!present(item.id(), content.number()) || repo.isEmpty()) {
                return Optional.empty();
            }
            Status status = item.fieldValueByName();
            boolean placed = status != null && status.name() != null;
            return Optional.of(new Board.Item(item.id(), repo.get(), content.number(),
                    Objects.requireNonNullElse(content.title(), ""), placed ? status.name() : null,
                    placed ? status.updatedAt() : null));
        }

        /** Where the next page starts, or null on the last page. */
        String nextPage() {
            PageInfo page = items.pageInfo();
            return page != null && Boolean.TRUE.equals(page.hasNextPage()) ? page.endCursor() : null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MoveData(@JsonProperty("updateProjectV2ItemFieldValue") Moved moved) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Moved(@JsonProperty("projectV2Item") MovedItem item) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record MovedItem(String id) {}

        Optional<String> itemId() {
            return Optional.ofNullable(moved).map(Moved::item).map(MovedItem::id);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoCommentJson(Long id, @JsonProperty("issue_url") String issueUrl, UserJson user,
            @JsonProperty("author_association") String authorAssociation, String body,
            @JsonProperty("created_at") String createdAt) {

        static Optional<List<RepoComment>> toComments(List<RepoCommentJson> page) {
            List<RepoComment> comments = new ArrayList<>();
            for (RepoCommentJson json : page) {
                if (!present(json.id, json.issueUrl, json.user, json.authorAssociation, json.createdAt)
                        || json.user.login() == null) {
                    return Optional.empty();
                }
                String number = json.issueUrl.substring(json.issueUrl.lastIndexOf('/') + 1);
                if (!number.matches("[1-9][0-9]{0,8}")) {
                    return Optional.empty();
                }
                comments.add(new RepoComment(json.id, Integer.parseInt(number), json.user.login(),
                        json.authorAssociation, Objects.requireNonNullElse(json.body, ""), json.createdAt));
            }
            return Optional.of(comments);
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
