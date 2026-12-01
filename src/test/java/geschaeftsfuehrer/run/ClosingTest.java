package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClosingTest {

    @Test
    void anOrdinaryMessageIsAllCommentAndNoReaction() {
        Closing closing = Closing.of("Status: ready\n\nHere is the plan.");

        assertThat(closing.reaction()).isEmpty();
        assertThat(closing.comment()).contains("Status: ready\n\nHere is the plan.");
    }

    @Test
    void aMessageThatIsOnlyAReactionLeavesNothingToComment() {
        Closing closing = Closing.of("React: +1");

        assertThat(closing.reaction()).contains("+1");
        assertThat(closing.comment()).isEmpty();
    }

    @Test
    void aStatusLineAloneIsNotWorthAComment() {
        Closing closing = Closing.of("Status: done\nReact: hooray\n");

        assertThat(closing.reaction()).contains("hooray");
        assertThat(closing.comment()).isEmpty();
    }

    @Test
    void wordsBesidesTheReactionAreStillCommentedWithoutTheReactionLine() {
        Closing closing = Closing.of("Status: done\nreact:  Rocket \n\nRenamed the button as asked.");

        assertThat(closing.reaction()).contains("rocket");
        assertThat(closing.comment()).contains("Status: done\n\nRenamed the button as asked.");
    }

    @Test
    void theReactionLineMayComeFirst() {
        Closing closing = Closing.of("React: eyes\nStatus: needs answer\nWhich colour?");

        assertThat(closing.reaction()).contains("eyes");
        assertThat(closing.comment()).contains("Status: needs answer\nWhich colour?");
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1", "-1", "laugh", "confused", "heart", "hooray", "rocket", "eyes"})
    void everyReactionGitHubHasCanBeAskedFor(String name) {
        assertThat(Closing.of("React: " + name).reaction()).contains(name);
    }

    @Test
    void somethingThatIsNotAGitHubReactionIsLeftAsText() {
        Closing closing = Closing.of("React: applause");

        assertThat(closing.reaction()).isEmpty();
        assertThat(closing.comment()).contains("React: applause");
    }

    @Test
    void aReactionLineFurtherDownIsJustText() {
        Closing closing = Closing.of("Status: done\nI did it.\nReact: +1");

        assertThat(closing.reaction()).isEmpty();
        assertThat(closing.comment()).contains("Status: done\nI did it.\nReact: +1");
    }

    @Test
    void aLineThatOnlyStartsLikeOneIsJustText() {
        assertThat(Closing.of("React: +1 because it was easy").reaction()).isEmpty();
        assertThat(Closing.of("Reactor: +1").reaction()).isEmpty();
    }
}
