package geschaeftsfuehrer.github.model;

import java.util.List;
import java.util.Optional;

/**
 * A Projects board as GitHub describes it right now: its columns (the options of its Status
 * field) and the issues on it. Pull requests and draft items are left out.
 *
 * @param id            the board's node id, needed to move an item
 * @param statusFieldId the Status field's node id; null when the board has no Status field
 */
public record Board(String id, String statusFieldId, List<Column> columns, List<Item> items) {

    public record Column(String id, String name) {}

    /**
     * An issue on the board.
     *
     * @param column the column it is in, or null when it has no status
     * @param since  when it got that status, as an ISO instant
     */
    public record Item(String id, RepoRef repo, int issueNumber, String title, String column, String since) {}

    public Optional<Column> column(String name) {
        return columns.stream().filter(column -> column.name().equals(name)).findFirst();
    }
}
