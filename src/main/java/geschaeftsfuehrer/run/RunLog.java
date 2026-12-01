package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Each run's log: a readable file, the agent's raw event stream beside it, and whoever is
 * watching live. The files are the record; the database only knows where they are by the run's id.
 */
@Component
public class RunLog {

    /** Someone watching a run. Throwing from either method means they have gone away. */
    public interface Watcher {

        void text(String text) throws IOException;

        void done() throws IOException;
    }

    private static final class Live {
        private final List<Watcher> watchers = new ArrayList<>();
    }

    private final Path runsDir;
    private final Map<Long, Live> live = new ConcurrentHashMap<>();

    RunLog(@Value("${geschaeftsfuehrer.data-dir}") Path dataDir) {
        // Absolute, because these paths are handed to docker, which reads a relative one as a volume name.
        this.runsDir = dataDir.toAbsolutePath().resolve("runs");
    }

    /** Everything that belongs to one run lives here. */
    public Path directory(long runId) {
        try {
            return Files.createDirectories(runsDir.resolve(Long.toString(runId)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Opens a run's log for writing. Until {@link #close}, watchers are kept waiting for more. */
    void open(long runId) {
        live.put(runId, new Live());
    }

    /** Adds an entry to the readable log and shows it to everyone watching. */
    void append(long runId, String entry) {
        String text = entry + "\n";
        Live run = live.computeIfAbsent(runId, id -> new Live());
        synchronized (run) {
            write(runId, "log.txt", text);
            run.watchers.removeIf(watcher -> !told(() -> watcher.text(text)));
        }
    }

    /** Keeps a line of the agent's event stream exactly as it arrived. */
    void raw(long runId, String line) {
        write(runId, "events.jsonl", line + "\n");
    }

    /** Tells everyone watching that there is nothing more to come. */
    void close(long runId) {
        Live run = live.remove(runId);
        if (run != null) {
            synchronized (run) {
                run.watchers.forEach(watcher -> told(watcher::done));
                run.watchers.clear();
            }
        }
    }

    /** The readable log so far. */
    public String read(long runId) {
        Path file = runsDir.resolve(Long.toString(runId)).resolve("log.txt");
        try {
            return Files.exists(file) ? Files.readString(file) : "";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Shows the watcher the log so far and then every new entry, without a gap or a repeat
     * in between. A run that is no longer being written to is done straight away.
     */
    public void watch(long runId, Watcher watcher) {
        Live run = live.get(runId);
        if (run == null) {
            if (told(() -> watcher.text(read(runId)))) {
                told(watcher::done);
            }
            return;
        }
        synchronized (run) {
            if (told(() -> watcher.text(read(runId)))) {
                if (live.get(runId) == run) {
                    run.watchers.add(watcher);
                } else {
                    told(watcher::done);
                }
            }
        }
    }

    private interface Telling {
        void tell() throws IOException;
    }

    private static boolean told(Telling telling) {
        try {
            telling.tell();
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private void write(long runId, String file, String text) {
        try {
            Files.writeString(directory(runId).resolve(file), text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
