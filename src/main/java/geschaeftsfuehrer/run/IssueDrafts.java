package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The issues a run wants raised. The agent has no way to reach GitHub, so it leaves one
 * markdown file per issue in a folder and the daemon files them. The folder is the agent's,
 * so it is read with suspicion: plain files only, bounded in size and number.
 *
 * @param notes what was left out and why, for the run's log
 */
public record IssueDrafts(List<Draft> drafts, List<String> notes) {

    /** The folder as the agent sees it. */
    static final String CONTAINER_PATH = "/geschaeftsfuehrer-issues";

    private static final long MAX_BYTES = 64 * 1024;
    private static final int MAX_TITLE = 200;

    record Draft(String title, String body) {}

    static IssueDrafts read(Path outbox, int limit) {
        List<Draft> drafts = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        int extra = 0;
        for (Path file : markdownFiles(outbox)) {
            String name = file.getFileName().toString();
            try {
                if (Files.size(file) > MAX_BYTES) {
                    notes.add("Skipped " + name + ": it is larger than 64 KB.");
                    continue;
                }
                String text = Files.readString(file).strip();
                String first = text.lines().findFirst().orElse("");
                String title = first.startsWith("#") ? first.substring(1).strip() : "";
                if (title.isEmpty()) {
                    notes.add("Skipped " + name + ": it does not start with a \"# Title\" line.");
                } else if (drafts.size() == limit) {
                    extra++;
                } else {
                    drafts.add(new Draft(title.length() > MAX_TITLE ? title.substring(0, MAX_TITLE) : title,
                            text.substring(first.length()).strip()));
                }
            } catch (IOException e) {
                notes.add("Skipped " + name + ": it could not be read.");
            }
        }
        if (extra > 0) {
            notes.add(extra + " more issue(s) were not filed: a run files at most " + limit + ".");
        }
        return new IssueDrafts(drafts, notes);
    }

    /** Plain {@code .md} files directly in the folder, by name. Links are never followed. */
    private static List<Path> markdownFiles(Path outbox) {
        if (!Files.isDirectory(outbox, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(outbox)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".md"))
                    .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
