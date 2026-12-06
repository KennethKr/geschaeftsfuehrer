package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** A stand-in for the supabase command: records how it was called, and with what environment. */
public final class TestSupabase {

    private final Path home;

    public TestSupabase(Path home) {
        this.home = home;
        try {
            Files.createDirectories(home);
            Path script = home.resolve("supabase");
            Files.writeString(script, """
                    #!/bin/bash
                    D='%s'
                    printf '%%s\\n' "$*" >> "$D/calls.log"
                    env | cut -d= -f1 | sort | tr '\\n' ' ' > "$D/environment"
                    case "$1" in
                      start) echo "Starting containers..."; [ -f "$D/start-fails" ] && { echo "failed to start postgres"; exit 1; }; exit 0 ;;
                      status) echo 'ANON_KEY="anon-key-for-tests"'; echo 'API_URL="http://127.0.0.1:30141"'; exit 0 ;;
                    esac
                    exit 0
                    """.formatted(home));
            script.toFile().setExecutable(true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String command() {
        return home.resolve("supabase").toString();
    }

    public void reset() {
        try (var files = Files.list(home)) {
            files.filter(file -> !file.getFileName().toString().equals("supabase")).forEach(file -> file.toFile().delete());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public TestSupabase flag(String name) {
        try {
            Files.writeString(home.resolve(name), "");
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<String> calls() {
        try {
            return Files.exists(home.resolve("calls.log")) ? Files.readAllLines(home.resolve("calls.log")) : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The names of the environment variables the last call saw. */
    public String environment() {
        try {
            return Files.readString(home.resolve("environment"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
