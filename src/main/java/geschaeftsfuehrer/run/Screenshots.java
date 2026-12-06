package geschaeftsfuehrer.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** The pictures an agent left in its screenshot folder, fit to be pushed and shown. */
final class Screenshots {

    private Screenshots() {}

    /**
     * The PNG and JPEG files in {@code folder}, by name, no more than {@code most} and none larger than
     * {@code largest} bytes. A name that is not plain letters, digits, dots, dashes and underscores is
     * renamed so it is: a file name ends up in a link.
     */
    static List<Path> in(Path folder, int most, long largest) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".+\\.(png|jpe?g)"))
                    .filter(file -> size(file) <= largest)
                    .sorted()
                    .limit(most)
                    .map(Screenshots::plainlyNamed)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path plainlyNamed(Path file) {
        String plain = file.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "-");
        if (plain.equals(file.getFileName().toString())) {
            return file;
        }
        try {
            return Files.move(file, file.resolveSibling(plain));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
