package geschaeftsfuehrer.github.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IssueRefTest {

    static final RepoRef HELLO = new RepoRef("octocat", "Hello-World");

    @ParameterizedTest
    @ValueSource(strings = {
            "https://github.com/octocat/Hello-World/issues/42",
            "  https://github.com/octocat/Hello-World/issues/42  ",
            "https://github.com/octocat/Hello-World/issues/42#issuecomment-7",
            "https://github.com/octocat/Hello-World/issues/42?notification=1",
            "https://github.com/octocat/Hello-World/issues/42/",
            "github.com/octocat/Hello-World/issues/42",
            "octocat/Hello-World#42",
    })
    void acceptsAnIssueWithItsRepo(String input) {
        assertThat(IssueRef.parse(input)).contains(new IssueRef(Optional.of(HELLO), 42));
    }

    @ParameterizedTest
    @ValueSource(strings = {"42", "#42", " 42 "})
    void acceptsABareNumber(String input) {
        assertThat(IssueRef.parse(input)).contains(new IssueRef(Optional.empty(), 42));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "0",
            "-3",
            "forty-two",
            "42abc",
            "12345678901",
            "https://github.com/octocat/Hello-World/pull/42",
            "https://github.com/octocat/Hello-World/issues/",
            "https://github.com/octocat/Hello-World/issues/42abc",
            "https://gitlab.com/octocat/Hello-World/issues/42",
            "https://github.com.evil.example/octocat/Hello-World/issues/42",
            "octocat/Hello-World",
            "octocat/Hello-World#",
            "octocat/Hello World#42",
    })
    void rejectsEverythingElse(String input) {
        assertThat(IssueRef.parse(input)).isEmpty();
    }
}
