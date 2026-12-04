package geschaeftsfuehrer.github;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.FiledIssue;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.github.model.Issue;
import geschaeftsfuehrer.github.model.IssueComment;
import geschaeftsfuehrer.github.model.IssueDraft;
import geschaeftsfuehrer.github.model.PullRequestDraft;
import geschaeftsfuehrer.github.model.Raised;
import geschaeftsfuehrer.github.model.RepoComment;
import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.secrets.Credentials;
import geschaeftsfuehrer.secrets.TokenSource;

/**
 * GitHub as Geschäftsführer uses it: repos, issues, comments and pull requests over the REST API
 * here, and project boards, which only GraphQL reaches, through {@link BoardQueries}.
 */
@Component
public class RestGitHubClient implements GitHubClient {

    private static final int PAGE_SIZE = 100;

    private final GitHubHttp http;
    private final BoardQueries boards;

    private RestGitHubClient(GitHubHttp http) {
        this.http = http;
        this.boards = new BoardQueries(http);
    }

    /** The same client acting with other credentials: an app's, where a project has chosen one. */
    public GitHubClient as(Credentials other) {
        return new RestGitHubClient(http.as(other));
    }

    @Autowired
    public RestGitHubClient(@Value("${geschaeftsfuehrer.github.api-url}") String apiUrl, TokenSource tokens) {
        this(new GitHubHttp(apiUrl, owner -> tokens.token()));
    }

    @Override
    public GitHubResult<GitHubRepo> getRepo(RepoRef ref) {
        return http.call(ref.owner(), HttpMethod.GET, repoPath(ref), null, 200, new ParameterizedTypeReference<RepoJson>() {},
                RepoJson::toRepo);
    }

    @Override
    public GitHubResult<Issue> getIssue(RepoRef ref, int number) {
        return http.call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues/" + number, null, 200,
                new ParameterizedTypeReference<IssueJson>() {}, IssueJson::toIssue);
    }

    @Override
    public GitHubResult<List<IssueComment>> listComments(RepoRef ref, int number) {
        return pages(page -> http.call(ref.owner(), HttpMethod.GET,
                repoPath(ref) + "/issues/" + number + "/comments?per_page=" + PAGE_SIZE + "&page=" + page, null,
                200, new ParameterizedTypeReference<List<CommentJson>>() {}, CommentJson::toComments));
    }

    @Override
    public GitHubResult<List<String>> listFiles(RepoRef ref, String branch) {
        return http.call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/git/trees/" + branch + "?recursive=1", null, 200,
                new ParameterizedTypeReference<TreeJson>() {}, TreeJson::files);
    }

    @Override
    public GitHubResult<String> createComment(RepoRef ref, int number, String body) {
        return http.call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/issues/" + number + "/comments", Map.of("body", body), 201,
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
        return http.call(ref.owner(), HttpMethod.POST, repoPath(ref) + to + "/reactions", Map.of("content", content), 201,
                new ParameterizedTypeReference<ReactionJson>() {}, json -> Optional.ofNullable(json.id()));
    }

    @Override
    public GitHubResult<String> createPullRequest(RepoRef ref, PullRequestDraft draft) {
        Map<String, String> body = Map.of(
                "title", draft.title(), "head", draft.head(), "base", draft.base(), "body", draft.body());
        return http.call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/pulls", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::url);
    }

    @Override
    public GitHubResult<Optional<String>> findOpenPullRequest(RepoRef ref, String branch) {
        return http.call(ref.owner(), HttpMethod.GET,
                repoPath(ref) + "/pulls?head=" + ref.owner() + ":" + branch + "&state=open&per_page=1", null, 200,
                new ParameterizedTypeReference<List<CreatedJson>>() {}, CreatedJson::firstUrl);
    }

    @Override
    public GitHubResult<Raised> createIssue(RepoRef ref, IssueDraft draft) {
        Map<String, Object> body = Map.of("title", draft.title(), "body", draft.body(), "labels", draft.labels());
        return http.call(ref.owner(), HttpMethod.POST, repoPath(ref) + "/issues", body, 201,
                new ParameterizedTypeReference<CreatedJson>() {}, CreatedJson::raised);
    }

    @Override
    public GitHubResult<String> addToBoard(BoardRef ref, Board board, String issueNodeId) {
        return boards.add(ref, board, issueNodeId);
    }

    @Override
    public GitHubResult<List<FiledIssue>> listFiled(RepoRef ref, String label) {
        return http.call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues?labels=" + label + "&state=all&per_page=" + PAGE_SIZE,
                null, 200, new ParameterizedTypeReference<List<FiledJson>>() {}, FiledJson::toFiled);
    }

    @Override
    public GitHubResult<List<String>> boardColumns(BoardRef board) {
        return boards.columns(board);
    }

    @Override
    public GitHubResult<Board> board(BoardRef board) {
        return boards.board(board);
    }

    @Override
    public GitHubResult<String> moveItem(BoardRef ref, Board board, String itemId, Board.Column column) {
        return boards.move(ref, board, itemId, column);
    }

    @Override
    public GitHubResult<List<RepoComment>> commentsSince(RepoRef ref, String since) {
        // Asked every few seconds and nearly always unchanged, so the first page is remembered.
        return pages(page -> http.call(ref.owner(), HttpMethod.GET, repoPath(ref) + "/issues/comments?since=" + since
                        + "&sort=created&direction=asc&per_page=" + PAGE_SIZE + "&page=" + page, null,
                200, new ParameterizedTypeReference<List<RepoCommentJson>>() {}, RepoCommentJson::toComments,
                page == 1 ? "comments " + repoPath(ref) : null));
    }

    /** Reads a REST list page by page until a page comes back short, or the page limit is reached. */
    private static <T> GitHubResult<List<T>> pages(Function<Integer, GitHubResult<List<T>>> fetch) {
        List<T> all = new ArrayList<>();
        for (int page = 1; page <= GitHubHttp.MAX_PAGES; page++) {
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

    private static String repoPath(RepoRef ref) {
        return "/repos/" + ref.owner() + "/" + ref.name();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserJson(String login, String type) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoJson(Long id, String name, UserJson owner, @JsonProperty("private") Boolean isPrivate,
            @JsonProperty("open_issues_count") Integer openIssues, @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("default_branch") String defaultBranch) {

        Optional<GitHubRepo> toRepo() {
            if (!GitHubHttp.present(id, name, owner, isPrivate, openIssues, htmlUrl, defaultBranch) || owner.login() == null) {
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
            if (!GitHubHttp.present(number, title, user, authorAssociation, htmlUrl) || user.login() == null) {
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
                if (!GitHubHttp.present(json.user, json.authorAssociation, json.createdAt) || json.user.login() == null) {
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
    private record TreeJson(List<Entry> tree) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Entry(String path, String type) {}

        /** The paths of the files, leaving out folders and submodules. */
        Optional<List<String>> files() {
            if (tree == null || tree.stream().anyMatch(entry -> entry.path() == null)) {
                return Optional.empty();
            }
            return Optional.of(tree.stream().filter(entry -> "blob".equals(entry.type())).map(Entry::path).toList());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CreatedJson(@JsonProperty("html_url") String htmlUrl, @JsonProperty("node_id") String nodeId) {

        Optional<String> url() {
            return Optional.ofNullable(htmlUrl);
        }

        Optional<Raised> raised() {
            return url().map(url -> new Raised(url, nodeId));
        }

        /** The first one's URL, if there is a first; empty when one lacks its URL. */
        static Optional<Optional<String>> firstUrl(List<CreatedJson> found) {
            return found.isEmpty() ? Optional.of(Optional.empty()) : found.get(0).url().map(Optional::of);
        }
    }

    /** The envelope every GraphQL answer comes in. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RepoCommentJson(Long id, @JsonProperty("issue_url") String issueUrl, UserJson user,
            @JsonProperty("author_association") String authorAssociation, String body,
            @JsonProperty("created_at") String createdAt) {

        static Optional<List<RepoComment>> toComments(List<RepoCommentJson> page) {
            List<RepoComment> comments = new ArrayList<>();
            for (RepoCommentJson json : page) {
                if (!GitHubHttp.present(json.id, json.issueUrl, json.user, json.authorAssociation, json.createdAt)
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
                if (!GitHubHttp.present(json.title, json.state)) {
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
