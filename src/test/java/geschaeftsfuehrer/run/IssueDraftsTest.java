package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import geschaeftsfuehrer.run.IssueDrafts.Draft;

class IssueDraftsTest {

    @TempDir
    Path outbox;

    @Test
    void eachMarkdownFileIsOneIssueWithItsFirstHeadingAsTheTitle() throws Exception {
        Files.writeString(outbox.resolve("02-debug.md"), "\n# Debug endpoint is public\n\nAnyone can call `/debug`.\n\n## Fix\nRemove it.\n");
        Files.writeString(outbox.resolve("01-sql.md"), "# SQL injection in search\nThe `q` parameter is concatenated.");

        IssueDrafts drafts = IssueDrafts.read(outbox, 20);

        assertThat(drafts.drafts()).containsExactly(
                new Draft("SQL injection in search", "The `q` parameter is concatenated."),
                new Draft("Debug endpoint is public", "Anyone can call `/debug`.\n\n## Fix\nRemove it."));
        assertThat(drafts.notes()).isEmpty();
    }

    @Test
    void anEmptyOrMissingOutboxMeansNothingToSay() {
        assertThat(IssueDrafts.read(outbox, 20)).isEqualTo(new IssueDrafts(List.of(), List.of()));
        assertThat(IssueDrafts.read(outbox.resolve("never-created"), 20)).isEqualTo(new IssueDrafts(List.of(), List.of()));
    }

    @Test
    void filesThatAreNotIssuesAreSkippedWithANote() throws Exception {
        Files.writeString(outbox.resolve("a-no-title.md"), "Just some text without a heading.");
        Files.writeString(outbox.resolve("b-empty-title.md"), "#   \nBody.");
        Files.writeString(outbox.resolve("c-not-markdown.txt"), "# Looks like one\nBody.");
        Files.writeString(outbox.resolve("d-title-only.md"), "# A title is enough");
        Files.createDirectory(outbox.resolve("e-folder.md"));

        IssueDrafts drafts = IssueDrafts.read(outbox, 20);

        assertThat(drafts.drafts()).containsExactly(new Draft("A title is enough", ""));
        assertThat(drafts.notes()).containsExactly(
                "Skipped a-no-title.md: it does not start with a \"# Title\" line.",
                "Skipped b-empty-title.md: it does not start with a \"# Title\" line.");
    }

    @Test
    void aLinkToAFileOutsideTheOutboxIsNeverRead() throws Exception {
        Path secret = Files.writeString(outbox.resolveSibling("host-secret.md"), "# Stolen\nfrom the host");
        Files.createSymbolicLink(outbox.resolve("link.md"), secret);

        assertThat(IssueDrafts.read(outbox, 20).drafts()).isEmpty();
    }

    @Test
    void onlyTheFirstFewAreFiledAndTheRestAreCounted() throws Exception {
        for (int i = 1; i <= 5; i++) {
            Files.writeString(outbox.resolve("0" + i + ".md"), "# Finding " + i + "\nBody.");
        }

        IssueDrafts drafts = IssueDrafts.read(outbox, 3);

        assertThat(drafts.drafts()).extracting(Draft::title).containsExactly("Finding 1", "Finding 2", "Finding 3");
        assertThat(drafts.notes()).containsExactly("2 more issue(s) were not filed: a run files at most 3.");
    }

    @Test
    void oneDraftOverTheLimitIsCountedToo() throws Exception {
        for (int i = 1; i <= 4; i++) {
            Files.writeString(outbox.resolve("0" + i + ".md"), "# Finding " + i + "\nBody.");
        }

        assertThat(IssueDrafts.read(outbox, 3).notes())
                .containsExactly("1 more issue(s) were not filed: a run files at most 3.");
    }

    @Test
    void aFileOfExactlyTheSizeLimitIsRead() throws Exception {
        Files.writeString(outbox.resolve("full.md"), "# Full\n" + "x".repeat(64 * 1024 - 7));

        IssueDrafts drafts = IssueDrafts.read(outbox, 20);

        assertThat(Files.size(outbox.resolve("full.md"))).isEqualTo(64 * 1024);
        assertThat(drafts.drafts()).extracting(Draft::title).containsExactly("Full");
        assertThat(drafts.notes()).isEmpty();
    }

    @Test
    void exactlyTheLimitIsFiledWithoutANote() throws Exception {
        for (int i = 1; i <= 3; i++) {
            Files.writeString(outbox.resolve("0" + i + ".md"), "# Finding " + i + "\nBody.");
        }

        assertThat(IssueDrafts.read(outbox, 3).notes()).isEmpty();
    }

    @Test
    void overlongTitlesAndHugeFilesAreKeptInBounds() throws Exception {
        Files.writeString(outbox.resolve("long-title.md"), "# " + "t".repeat(300) + "\nBody.");
        Files.writeString(outbox.resolve("huge.md"), "# Huge\n" + "x".repeat(70_000));
        Files.writeString(outbox.resolve("just-fits.md"), "# Fits\n" + "x".repeat(60_000));

        IssueDrafts drafts = IssueDrafts.read(outbox, 20);

        assertThat(drafts.drafts()).extracting(Draft::title).containsExactly("Fits", "t".repeat(200));
        assertThat(drafts.notes()).containsExactly("Skipped huge.md: it is larger than 64 KB.");
    }
}
