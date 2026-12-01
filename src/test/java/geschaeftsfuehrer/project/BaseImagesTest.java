package geschaeftsfuehrer.project;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import geschaeftsfuehrer.project.BaseImages.Suggestion;

class BaseImagesTest {

    @ParameterizedTest
    @CsvSource({
            "pubspec.yaml, ghcr.io/cirruslabs/flutter:stable",
            "app/src/main/AndroidManifest.xml, ghcr.io/cirruslabs/android-sdk:36",
            "pom.xml, maven:3-eclipse-temurin-21",
            "build.gradle, gradle:jdk21",
            "build.gradle.kts, gradle:jdk21",
            "go.mod, golang:1",
            "Shop.sln, mcr.microsoft.com/dotnet/sdk:10.0",
            "src/Shop/Shop.csproj, mcr.microsoft.com/dotnet/sdk:10.0",
            "lib/Lib.fsproj, mcr.microsoft.com/dotnet/sdk:10.0",
            "Cargo.toml, rust:1",
            "pyproject.toml, python:3",
            "requirements.txt, python:3",
            "Gemfile, ruby:3",
    })
    void aRepoIsKnownByTheFileThatBuildsIt(String file, String image) {
        assertThat(BaseImages.suggest(List.of("README.md", file)).map(Suggestion::image)).contains(image);
    }

    @Test
    void theSuggestionSaysWhichFileItWentBy() {
        assertThat(BaseImages.suggest(List.of("backend/pom.xml")))
                .contains(new Suggestion("maven:3-eclipse-temurin-21", "backend/pom.xml"));
    }

    @Test
    void aNodeProjectOrAnUnknownOneIsLeftOnTheDefaultImage() {
        assertThat(BaseImages.suggest(List.of("package.json", "src/index.ts"))).isEmpty();
        assertThat(BaseImages.suggest(List.of("README.md", "notes/todo.txt"))).isEmpty();
        assertThat(BaseImages.suggest(List.of())).isEmpty();
    }

    @Test
    void aFlutterAppIsNotMistakenForTheAndroidAppInsideIt() {
        assertThat(BaseImages.suggest(List.of("android/app/src/main/AndroidManifest.xml", "android/build.gradle",
                "pubspec.yaml")).map(Suggestion::image)).contains("ghcr.io/cirruslabs/flutter:stable");
    }

    @Test
    void anAndroidAppIsNotMistakenForPlainGradle() {
        assertThat(BaseImages.suggest(List.of("build.gradle.kts", "app/src/main/AndroidManifest.xml"))
                .map(Suggestion::image)).contains("ghcr.io/cirruslabs/android-sdk:36");
    }

    @Test
    void whatSitsAtTheTopOfTheRepoWinsOverWhatIsTuckedAway() {
        assertThat(BaseImages.suggest(List.of("tools/gen/pom.xml", "go.mod")).map(Suggestion::image))
                .contains("golang:1");
        assertThat(BaseImages.suggest(List.of("docs/site/Gemfile", "services/api/go.mod", "services/pom.xml"))
                .map(Suggestion::image)).contains("maven:3-eclipse-temurin-21");
    }

    @Test
    void aFileThatOnlyLooksLikeOneIsNotCounted() {
        assertThat(BaseImages.suggest(List.of("docs/pom.xml.md", "my-go.mod", "notpubspec.yaml", "x/Cargo.toml.bak")))
                .isEmpty();
    }

    @Test
    void vendoredAndBuiltFoldersDoNotDecide() {
        assertThat(BaseImages.suggest(List.of("node_modules/x/go.mod", "vendor/y/pom.xml", "build/Cargo.toml",
                "target/pom.xml", ".github/Gemfile", "package.json"))).isEmpty();
    }
}
