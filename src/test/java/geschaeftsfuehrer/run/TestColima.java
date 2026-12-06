package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** A stand-in for the colima command: records how it was called. Tests never start a real VM. */
public final class TestColima {

    private final Path home;

    public TestColima(Path home) {
        this.home = home;
        try {
            Files.createDirectories(home);
            Path script = home.resolve("colima");
            Files.writeString(script, """
                    #!/bin/bash
                    D='%s'
                    printf '%%s\\n' "$*" >> "$D/calls.log"
                    case "$1" in
                      status) [ -f "$D/stopped" ] && exit 1; exit 0 ;;
                      start) echo "INFO starting colima"; [ -f "$D/start-fails" ] && { echo "FATA disk full"; exit 1; }; rm -f "$D/stopped"; exit 0 ;;
                      ssh) [ -f "$D/module-fails" ] && { echo "modprobe: FATAL"; exit 1; }; exit 0 ;;
                    esac
                    exit 0
                    """.formatted(home));
            script.toFile().setExecutable(true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String command() {
        return home.resolve("colima").toString();
    }

    /** Forgets everything the previous test set up or recorded. */
    public void reset() {
        try (var files = Files.list(home)) {
            files.filter(file -> !file.getFileName().toString().equals("colima")).forEach(file -> file.toFile().delete());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public TestColima flag(String name) {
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
}
