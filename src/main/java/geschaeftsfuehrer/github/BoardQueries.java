package geschaeftsfuehrer.github;

import static geschaeftsfuehrer.github.GitHubResult.failed;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import geschaeftsfuehrer.github.GitHubResult.Failure;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.github.model.RepoRef;

/** Project boards. They are only reachable through GitHub's GraphQL API. */
final class BoardQueries {

    private final GitHubHttp http;

    BoardQueries(GitHubHttp http) {
        this.http = http;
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

    private static final String ADD = "mutation($board: ID!, $content: ID!) {"
            + " addProjectV2ItemById(input: { projectId: $board, contentId: $content }) { item { id } } }";

    /** Puts an issue on the board. Answers the id of its card, which has no column yet. */
    GitHubResult<String> add(BoardRef ref, Board board, String issueNodeId) {
        return graphql(ref.owner(), ADD, Map.of("board", board.id(), "content", issueNodeId), Failure.UNAUTHORISED,
                new ParameterizedTypeReference<GraphQlJson<AddData>>() {}, AddData::itemId);
    }

    /** A board's columns: the options of its Status field. */
    GitHubResult<List<String>> columns(BoardRef board) {
        return graphql(board.owner(), boardQuery(board, false), boardVariables(board, null), Failure.NOT_FOUND,
                new ParameterizedTypeReference<GraphQlJson<BoardData>>() {},
                data -> data.board().map(json -> json.columns().stream().map(Board.Column::name).toList()));
    }

    /** The whole board: its columns and every issue on it, read page by page. */
    GitHubResult<Board> board(BoardRef board) {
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
            if (after == null || page == GitHubHttp.MAX_PAGES) {
                return new GitHubResult.Ok<>(new Board(json.id(), json.statusFieldId(), json.columns(),
                        List.copyOf(items)));
            }
        }
    }

    /** Moves a card to a column. Answers the card's id. */
    GitHubResult<String> move(BoardRef ref, Board board, String itemId, Board.Column column) {
        Map<String, Object> variables = Map.of("board", board.id(), "item", itemId,
                "field", board.statusFieldId(), "option", column.id());
        return graphql(ref.owner(), MOVE, variables, Failure.UNAUTHORISED,
                new ParameterizedTypeReference<GraphQlJson<MoveData>>() {}, MoveData::itemId);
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
        GitHubResult<GraphQlJson<D>> answer = http.call(owner, HttpMethod.POST, "/graphql", body, 200, json, Optional::of);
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
            if (!GitHubHttp.present(item.id(), content.number()) || repo.isEmpty()) {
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
    private record AddData(@JsonProperty("addProjectV2ItemById") Added added) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record Added(AddedItem item) {}

        @JsonIgnoreProperties(ignoreUnknown = true)
        private record AddedItem(String id) {}

        Optional<String> itemId() {
            return Optional.ofNullable(added).map(Added::item).map(AddedItem::id);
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
}
