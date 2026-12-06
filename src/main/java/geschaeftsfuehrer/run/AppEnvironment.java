package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What a run's own environment holds, read from the repo it works on: a phone when the repo has an
 * Android app, and a database when its default branch has a Supabase config. Nothing is asked of the
 * person; the repo decides.
 *
 * @param supabaseConfig the default branch's {@code supabase/config.toml}, or null when there is none
 */
public record AppEnvironment(boolean phone, String supabaseConfig) {

    static final AppEnvironment NONE = new AppEnvironment(false, null);

    /** The same, without the phone: for where no phone can run. */
    AppEnvironment withoutPhone() {
        return new AppEnvironment(false, supabaseConfig);
    }

    public boolean database() {
        return supabaseConfig != null;
    }

    /** What the repo calls for: {@code supabaseConfig} as it is on the default branch, or null. */
    static AppEnvironment of(Path repo, String supabaseConfig) {
        return new AppEnvironment(hasAndroidApp(repo), supabaseConfig);
    }

    /** Folders that hold build output, dependencies or git's own files, not the repo's app. */
    private static final Set<String> NOT_THE_APP = Set.of(".git", "build", "node_modules", ".gradle", ".dart_tool", "Pods");

    private static boolean hasAndroidApp(Path repo) {
        AtomicBoolean android = new AtomicBoolean();
        try {
            Files.walkFileTree(repo, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    return NOT_THE_APP.contains(directory.getFileName().toString())
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (file.getFileName().toString().equals("AndroidManifest.xml")) {
                        android.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return android.get();
    }
}
