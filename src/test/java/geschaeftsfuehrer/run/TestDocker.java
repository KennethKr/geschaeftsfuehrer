package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A stand-in for the docker command: a shell script that records how it was called and
 * plays back a recorded agent. Tests never start a real container.
 */
public final class TestDocker {

    private final Path home;

    public TestDocker(Path home) {
        this.home = home;
        try {
            Files.createDirectories(home);
            Path script = home.resolve("docker");
            Files.writeString(script, """
                    #!/bin/bash
                    D='%s'
                    printf '%%s\\n' "$*" >> "$D/calls.log"
                    printf '%%s\\n' "$DOCKER_HOST" >> "$D/hosts.log"
                    case "$1" in
                      image) [ -f "$D/image-missing" ] && exit 1; exit 0 ;;
                      build) echo "Step 1/1 : FROM fake"; [ -f "$D/build-fails" ] && exit 1; rm -f "$D/image-missing"; exit 0 ;;
                      network) [ "$2" = create ] && [ -f "$D/network-fails" ] && { echo "Error response from daemon: pool overlaps"; exit 1; }; exit 0 ;;
                      stop) touch "$D/stop-requested"; exit 0 ;;
                      exec) case "$*" in *screencap*) printf 'PNG-OF-THE-SCREEN'; exit 0 ;; esac; [ -f "$D/phone-never-boots" ] && exit 1; echo 1; exit 0 ;;
                      inspect) echo 172.18.0.3; exit 0 ;;
                      run)
                        case "$*" in *--network-alias?phone*) [ -f "$D/phone-fails" ] && { echo "Unable to find image"; exit 125; }; exit 0 ;; esac
                        case "$*" in *--privileged*) [ -f "$D/firewall-fails" ] && exit 1; exit 0 ;; esac
                        printf '%%s' "$CLAUDE_CODE_OAUTH_TOKEN" > "$D/token-seen"
                        while [ $# -gt 0 ]; do
                          if [ "$1" = --volume ]; then case "$2" in /*) ;; *) echo "docker: Error response from daemon: \"${2%%%%:*}\" includes invalid characters for a local volume name. If you intended to pass a host directory, use absolute path"; exit 125 ;; esac; fi
                          case "$2" in *:/repo) REPO="${2%%:/repo}" ;; *:/geschaeftsfuehrer:ro) INPUT="${2%%:/geschaeftsfuehrer:ro}" ;; *:/home/agent/.claude/skills:ro) SKILLS="${2%%:/home/agent/.claude/skills:ro}" ;; *:/geschaeftsfuehrer-issues) ISSUES="${2%%:/geschaeftsfuehrer-issues}" ;; *:/home/agent/.claude/projects) SESSIONS="${2%%:/home/agent/.claude/projects}" ;; ANDROID_SERIAL=*) ANDROID_SERIAL="${2#ANDROID_SERIAL=}" ;; *:/geschaeftsfuehrer-screenshots) SCREENSHOTS="${2%%:/geschaeftsfuehrer-screenshots}" ;; SUPABASE_URL=*) SUPABASE_URL="${2#SUPABASE_URL=}" ;; SUPABASE_ANON_KEY=*) SUPABASE_ANON_KEY="${2#SUPABASE_ANON_KEY=}" ;; SUPABASE_DB_URL=*) SUPABASE_DB_URL="${2#SUPABASE_DB_URL=}" ;; GESCHAEFTSFUEHRER_RESUME=*) GESCHAEFTSFUEHRER_RESUME="${2#GESCHAEFTSFUEHRER_RESUME=}" ;; esac
                          shift
                        done
                        export D REPO INPUT SKILLS ISSUES SESSIONS GESCHAEFTSFUEHRER_RESUME ANDROID_SERIAL SCREENSHOTS SUPABASE_URL SUPABASE_ANON_KEY SUPABASE_DB_URL
                        [ -f "$D/agent.sh" ] && { bash "$D/agent.sh" || exit $?; }
                        [ -f "$D/stream.jsonl" ] && cat "$D/stream.jsonl"
                        exit 0 ;;
                    esac
                    exit 0
                    """.formatted(home));
            script.toFile().setExecutable(true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String command() {
        return home.resolve("docker").toString();
    }

    /** Forgets everything the previous test set up or recorded. */
    public void reset() {
        try (var files = Files.list(home)) {
            files.filter(file -> !file.getFileName().toString().equals("docker")).forEach(file -> file.toFile().delete());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The container prints this recorded event stream and exits. */
    public TestDocker stream(String fixture) {
        return write("stream.jsonl", String.join("\n", AgentEventsTest.lines(fixture)) + "\n");
    }

    /** Shell the "agent" runs in the container before the stream. It sees $REPO, $INPUT, $SKILLS, $ISSUES, $SESSIONS, $GESCHAEFTSFUEHRER_RESUME and $D. */
    public TestDocker agent(String shell) {
        return write("agent.sh", shell + "\n");
    }

    public TestDocker flag(String name) {
        return write(name, "");
    }

    public List<String> calls() {
        return lines("calls.log");
    }

    /** The DOCKER_HOST each call was made with. */
    public List<String> hosts() {
        return lines("hosts.log");
    }

    public String tokenSeenByContainer() {
        return String.join("\n", lines("token-seen"));
    }

    /** What a file the "agent" left in the docker home holds; empty when it is not there. */
    public String file(String name) {
        return String.join("\n", lines(name));
    }

    public boolean exists(String name) {
        return Files.exists(home.resolve(name));
    }

    private List<String> lines(String name) {
        try {
            return Files.exists(home.resolve(name)) ? Files.readAllLines(home.resolve(name)) : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private TestDocker write(String name, String content) {
        try {
            Files.writeString(home.resolve(name), content);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
