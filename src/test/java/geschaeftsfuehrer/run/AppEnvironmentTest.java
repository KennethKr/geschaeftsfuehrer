package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppEnvironmentTest {

    @TempDir
    Path repo;

    @Test
    void aRepoWithAnAndroidAppGetsAPhone() throws Exception {
        manifest("app/android/app/src/main/AndroidManifest.xml");

        assertThat(AppEnvironment.of(repo, null).phone()).isTrue();
    }

    @Test
    void aRepoWithoutOneGetsNoPhone() throws Exception {
        Files.writeString(repo.resolve("README.md"), "# A web app\n");

        assertThat(AppEnvironment.of(repo, null).phone()).isFalse();
    }

    @Test
    void manifestsInBuildOutputOrDependenciesDoNotCount() throws Exception {
        manifest("app/build/intermediates/merged_manifest/AndroidManifest.xml");
        manifest("node_modules/some-library/android/src/main/AndroidManifest.xml");
        manifest(".git/AndroidManifest.xml");

        assertThat(AppEnvironment.of(repo, null).phone()).isFalse();
    }

    private void manifest(String path) throws Exception {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<manifest/>\n");
    }

    @Test
    void whereNoPhoneCanRunTheRepoGetsOnlyItsDatabase() throws Exception {
        manifest("app/android/app/src/main/AndroidManifest.xml");

        AppEnvironment environment = AppEnvironment.of(repo, "project_id = \"x\"\n").withoutPhone();

        assertThat(environment.phone()).isFalse();
        assertThat(environment.database()).isTrue();
    }
}
