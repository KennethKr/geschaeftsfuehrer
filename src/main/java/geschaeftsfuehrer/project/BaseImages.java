package geschaeftsfuehrer.project;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which base image a repo's files point to. A repo has one base image, so the file nearest the
 * top of the repo decides; a Node project needs none, since the default base is Node.
 */
public final class BaseImages {

    /**
     * @param image the base image suggested
     * @param by    the file in the repo that gave it away
     */
    public record Suggestion(String image, String by) {}

    private record Sign(Predicate<String> file, String image) {}

    private static final String ANDROID = "ghcr.io/cirruslabs/android-sdk:36";
    private static final String GRADLE = "gradle:jdk21";
    private static final String MANIFEST = "AndroidManifest.xml";

    /** In order of preference when two sit equally near the top. */
    private static final List<Sign> SIGNS = List.of(
            new Sign(named("pubspec.yaml"), "ghcr.io/cirruslabs/flutter:stable"),
            new Sign(named(MANIFEST), ANDROID),
            new Sign(named("pom.xml"), "maven:3-eclipse-temurin-21"),
            new Sign(named("build.gradle", "build.gradle.kts"), GRADLE),
            new Sign(named("go.mod"), "golang:1"),
            new Sign(file -> file.endsWith(".sln") || file.endsWith(".csproj") || file.endsWith(".fsproj"),
                    "mcr.microsoft.com/dotnet/sdk:10.0"),
            new Sign(named("Cargo.toml"), "rust:1"),
            new Sign(named("pyproject.toml", "requirements.txt"), "python:3"),
            new Sign(named("Gemfile"), "ruby:3"));

    /** Folders that hold other people's code or what a build left behind. */
    private static final Set<String> NOT_THE_REPOS_OWN =
            Set.of("node_modules", "vendor", "third_party", "build", "target", "dist", ".git", ".github");

    private BaseImages() {}

    /** @param paths every file in the repo, as paths from its top */
    public static Optional<Suggestion> suggest(List<String> paths) {
        List<String> own = paths.stream().filter(BaseImages::own).toList();
        Suggestion best = null;
        int bestDepth = Integer.MAX_VALUE;
        for (Sign sign : SIGNS) {
            for (String path : own) {
                int depth = depth(path);
                if (depth < bestDepth && sign.file().test(name(path))) {
                    best = new Suggestion(sign.image(), path);
                    bestDepth = depth;
                }
            }
        }
        if (best != null && best.image().equals(GRADLE)) {
            // Gradle builds an Android app too, and then the Android SDK is what the repo needs.
            Optional<String> manifest = own.stream().filter(path -> name(path).equals(MANIFEST)).findFirst();
            if (manifest.isPresent()) {
                return Optional.of(new Suggestion(ANDROID, manifest.get()));
            }
        }
        return Optional.ofNullable(best);
    }

    private static Predicate<String> named(String... names) {
        Set<String> wanted = Set.of(names);
        return wanted::contains;
    }

    private static boolean own(String path) {
        String[] parts = path.split("/");
        for (int folder = 0; folder < parts.length - 1; folder++) {
            if (NOT_THE_REPOS_OWN.contains(parts[folder])) {
                return false;
            }
        }
        return true;
    }

    private static int depth(String path) {
        return (int) path.chars().filter(character -> character == '/').count();
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
