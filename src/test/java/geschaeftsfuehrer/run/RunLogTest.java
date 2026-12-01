package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunLogTest {

    /** Remembers what it was shown. */
    static class Recorder implements RunLog.Watcher {

        final List<String> seen = new ArrayList<>();

        @Override
        public void text(String text) throws IOException {
            seen.add(text);
        }

        @Override
        public void done() {
            seen.add("<done>");
        }
    }

    @TempDir
    Path data;

    RunLog log;

    @BeforeEach
    void openRun() {
        log = new RunLog(data);
        log.open(7);
    }

    @Test
    void keepsTheReadableLogAndTheRawEventsInTheRunsDirectory() throws Exception {
        log.append(7, "first");
        log.append(7, "second\nline");
        log.raw(7, "{\"type\":\"result\"}");

        assertThat(log.read(7)).isEqualTo("first\nsecond\nline\n");
        assertThat(Files.readString(data.resolve("runs/7/log.txt"))).isEqualTo("first\nsecond\nline\n");
        assertThat(Files.readString(data.resolve("runs/7/events.jsonl"))).isEqualTo("{\"type\":\"result\"}\n");
        assertThat(log.directory(7)).isEqualTo(data.resolve("runs/7"));
    }

    @Test
    void aRunsDirectoryIsAbsoluteEvenWhenTheDataDirIsNot() {
        // Docker reads a relative path in --volume as the name of a volume, not as a folder.
        RunLog relative = new RunLog(Path.of("target/relative-data-dir"));

        assertThat(relative.directory(7)).isAbsolute()
                .isEqualTo(Path.of("target/relative-data-dir/runs/7").toAbsolutePath());
    }

    @Test
    void aRunWithoutALogReadsAsEmpty() {
        assertThat(log.read(99)).isEmpty();
    }

    @Test
    void aWatcherSeesTheLogSoFarThenEachNewEntryThenTheEnd() {
        Recorder watcher = new Recorder();
        log.append(7, "before");

        log.watch(7, watcher);
        log.append(7, "after");
        log.close(7);

        assertThat(watcher.seen).containsExactly("before\n", "after\n", "<done>");
    }

    @Test
    void watchingAFinishedRunReplaysItAndEndsStraightAway() {
        Recorder watcher = new Recorder();
        log.append(7, "all of it");
        log.close(7);

        log.watch(7, watcher);
        log.append(7, "written after closing");

        assertThat(watcher.seen).containsExactly("all of it\n", "<done>");
    }

    @Test
    void aWatcherThatHasGoneAwayIsDroppedAndTheOthersCarryOn() {
        Recorder staying = new Recorder();
        List<String> shownToLeaver = new ArrayList<>();
        RunLog.Watcher leaving = new RunLog.Watcher() {

            @Override
            public void text(String text) throws IOException {
                shownToLeaver.add(text);
                if (shownToLeaver.size() == 2) {
                    throw new IOException("browser tab closed");
                }
            }

            @Override
            public void done() {
                shownToLeaver.add("<done>");
            }
        };
        log.watch(7, leaving);
        log.watch(7, staying);

        log.append(7, "one");
        log.append(7, "two");
        log.close(7);

        assertThat(shownToLeaver).containsExactly("", "one\n");
        assertThat(staying.seen).containsExactly("", "one\n", "two\n", "<done>");
        assertThat(log.read(7)).isEqualTo("one\ntwo\n");
    }

    @Test
    void aWatcherThatFailsOnTheReplayIsNeverAdded() {
        List<String> shown = new ArrayList<>();
        RunLog.Watcher broken = new RunLog.Watcher() {

            @Override
            public void text(String text) throws IOException {
                shown.add(text);
                throw new IOException("gone before it started");
            }

            @Override
            public void done() {
                shown.add("<done>");
            }
        };
        log.append(7, "before");

        log.watch(7, broken);
        log.append(7, "after");
        log.close(7);

        assertThat(shown).containsExactly("before\n");
    }
}
