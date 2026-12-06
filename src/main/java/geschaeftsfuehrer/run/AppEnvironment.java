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
 * Android app. Nothing is asked of the person; the repo decides.
 */
public record AppEnvironment(boolean phone) {

    static final AppEnvironment NONE = new AppEnvironment(false);

    /** Folders that hold build output, dependencies or git's own files, not the repo's app. */
    private static final Set<String> NOT_THE_APP = Set.of(".git", "build", "node_modules", ".gradle", ".dart_tool", "Pods");

    static AppEnvironment of(Path repo) {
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
        return new AppEnvironment(android.get());
    }
}
