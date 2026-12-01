package geschaeftsfuehrer.github.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RepoRefTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "octocat/Hello-World",
            "  octocat/Hello-World  ",
            "https://github.com/octocat/Hello-World",
            "https://github.com/octocat/Hello-World/",
            "https://github.com/octocat/Hello-World.git",
            "https://github.com/octocat/Hello-World/issues/12",
            "http://github.com/octocat/Hello-World",
            "github.com/octocat/Hello-World",
    })
    void acceptsOwnerSlashNameAndGitHubUrls(String input) {
        assertThat(RepoRef.parse(input)).contains(new RepoRef("octocat", "Hello-World"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "octocat",
            "octocat/",
            "/Hello-World",
            "octocat/Hello World",
            "octocat/Hello-World?tab=readme",
            "octocat/../admin",
            "octocat/..",
            "https://gitlab.com/octocat/Hello-World",
            "https://github.com.evil.example/octocat/Hello-World",
            "octo cat/Hello-World",
    })
    void rejectsEverythingElse(String input) {
        assertThat(RepoRef.parse(input)).isEqualTo(Optional.empty());
    }

    @org.junit.jupiter.api.Test
    void keepsDotsInsideARepoName() {
        assertThat(RepoRef.parse("jervell/formann.github.io")).contains(new RepoRef("jervell", "formann.github.io"));
    }
}
