package geschaeftsfuehrer.github.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BoardRefTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://github.com/orgs/acme/projects/7",
            "  https://github.com/orgs/acme/projects/7  ",
            "https://github.com/orgs/acme/projects/7/views/2",
            "https://github.com/orgs/acme/projects/7?pane=issue",
            "github.com/orgs/acme/projects/7",
    })
    void acceptsAnOrganisationsBoard(String input) {
        assertThat(BoardRef.parse(input)).contains(new BoardRef(true, "acme", 7));
    }

    @Test
    void acceptsAUsersBoardAndKeepsThemApart() {
        assertThat(BoardRef.parse("https://github.com/users/octocat/projects/2")).contains(new BoardRef(false, "octocat", 2));
    }

    @Test
    void writesTheBoardsAddressTheSameWhateverWasPasted() {
        assertThat(BoardRef.parse("github.com/orgs/acme/projects/7/views/2?x=1").orElseThrow().url())
                .isEqualTo("https://github.com/orgs/acme/projects/7");
        assertThat(new BoardRef(false, "octocat", 2).url()).isEqualTo("https://github.com/users/octocat/projects/2");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "7",
            "https://github.com/acme/projects/7",
            "https://github.com/orgs/acme/projects/",
            "https://github.com/orgs/acme/projects/0",
            "https://github.com/orgs/acme/projects/7abc",
            "https://github.com/orgs/ac me/projects/7",
            "https://github.com/octocat/Hello-World/projects/1",
            "https://gitlab.com/orgs/acme/projects/7",
            "https://github.com.evil.example/orgs/acme/projects/7",
    })
    void rejectsEverythingElse(String input) {
        assertThat(BoardRef.parse(input)).isEmpty();
    }
}
