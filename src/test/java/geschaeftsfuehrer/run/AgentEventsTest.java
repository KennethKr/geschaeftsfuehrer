package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class AgentEventsTest {

    @Test
    void aSuccessfulStreamReadsAsAShortStoryOfWhatTheAgentDid() {
        List<AgentEvent> events = read("stream-success.jsonl");

        assertThat(events.stream().flatMap(event -> event.lines().stream())).containsExactly(
                "Agent started: claude-opus-5-5, Claude Code 2.1.243",
                "I'll look at the greeting code first.",
                "→ Read: /repo/src/greeting.py",
                "→ Bash: python -m pytest -q …",
                "✗ 1 failed, 3 passed …",
                "API retry 1 of 10 (status 529)",
                "→ Edit: /repo/src/greeting.py",
                "→ Grep: DAYS\\[",
                "→ TodoWrite",
                "Fixed the Sunday greeting.\n\nThe weekday lookup was off by one; I corrected it and added a test.",
                "Finished in 1m 33s after 7 turns.");
    }

    @Test
    void theOutcomeIsTheLastResultEvent() {
        List<AgentEvent> events = read("stream-success.jsonl");

        assertThat(events.subList(0, events.size() - 1)).allMatch(event -> event.outcome().isEmpty());
        assertThat(events.getLast().outcome()).contains(new AgentEvent.Outcome(true,
                "Fixed the Sunday greeting.\n\nThe weekday lookup was off by one; I corrected it and added a test."));
    }

    @Test
    void aResultThatCallsItselfSuccessButCarriesAnErrorIsAFailure() {
        List<AgentEvent> events = read("stream-auth-failed.jsonl");

        assertThat(events.getLast().outcome()).contains(new AgentEvent.Outcome(false,
                "Failed to authenticate: OAuth session expired and could not be refreshed"));
    }

    @Test
    void linesThatAreNotEventsAreSkipped() {
        assertThat(List.of("", "   ", "{\"type\":\"assist", "  {\"type\":", "{\"type\":\"mystery\"}", "{}"))
                .allSatisfy(line -> assertThat(AgentEvents.read(line)).isEqualTo(new AgentEvent(List.of(), Optional.empty())));
    }

    @Test
    void plainTextIsShownAsItIsBecauseItIsUsuallyTheReasonARunCouldNotStart() {
        String dockerError = "docker: Error response from daemon: invalid volume name";

        assertThat(AgentEvents.read(dockerError)).isEqualTo(new AgentEvent(List.of(dockerError), Optional.empty()));
        assertThat(AgentEvents.read("  Run 'docker run --help' for more information  ").lines())
                .containsExactly("Run 'docker run --help' for more information");
        assertThat(AgentEvents.read("[1,2]").lines()).containsExactly("[1,2]");
    }

    @Test
    void aRejectedRateLimitIsReported() {
        assertThat(AgentEvents.read("{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"rejected\"}}").lines())
                .containsExactly("Claude usage limit reached.");
    }

    @Test
    void aResultWithoutTextHasAnEmptyOne() {
        assertThat(AgentEvents.read("{\"type\":\"result\",\"is_error\":false,\"duration_ms\":900,\"num_turns\":1}"))
                .isEqualTo(new AgentEvent(List.of("Finished in 0s after 1 turns."),
                        Optional.of(new AgentEvent.Outcome(true, ""))));
    }

    @Test
    void anEventWithMissingNumbersShowsZeros() {
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"api_retry\"}").lines())
                .containsExactly("API retry 0 of 0 (status 0)");
        assertThat(AgentEvents.read("{\"type\":\"result\",\"is_error\":false}").lines())
                .containsExactly("Finished in 0s after 0 turns.");
    }

    @Test
    void aResultThatDoesNotSayWhetherItFailedIsTreatedAsAFailure() {
        assertThat(AgentEvents.read("{\"type\":\"result\",\"result\":\"Done?\"}").outcome())
                .contains(new AgentEvent.Outcome(false, "Done?"));
    }

    @Test
    void durationsOfAMinuteOrMoreAreShownInMinutes() {
        assertThat(AgentEvents.read("{\"type\":\"result\",\"is_error\":false,\"duration_ms\":59999}").lines())
                .containsExactly("Finished in 59s after 0 turns.");
        assertThat(AgentEvents.read("{\"type\":\"result\",\"is_error\":false,\"duration_ms\":60000}").lines())
                .containsExactly("Finished in 1m 0s after 0 turns.");
    }

    @Test
    void aToolDetailOfExactlyTheLimitIsShownWhole() {
        String command = "x".repeat(120);

        assertThat(AgentEvents.read("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\","
                + "\"name\":\"Bash\",\"input\":{\"command\":\"" + command + "\"}}]}}").lines())
                .containsExactly("→ Bash: " + command);
    }

    @Test
    void longToolDetailsAreCutShort() {
        String command = "x".repeat(300);

        assertThat(AgentEvents.read("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\","
                + "\"name\":\"Bash\",\"input\":{\"command\":\"" + command + "\"}}]}}").lines())
                .containsExactly("→ Bash: " + "x".repeat(120) + " …");
    }

    @Test
    void anAssistantMessageWithPlainTextContentIsShown() {
        assertThat(AgentEvents.read("{\"type\":\"assistant\",\"message\":{\"content\":\"plain\"}}").lines()).isEmpty();
        assertThat(AgentEvents.read("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"  \"}]}}")
                .lines()).isEmpty();
    }

    static List<AgentEvent> read(String fixture) {
        return lines(fixture).stream().map(AgentEvents::read).toList();
    }

    static List<String> lines(String fixture) {
        try (var in = AgentEventsTest.class.getResourceAsStream("/agent/" + fixture)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void theLineThatStartsTheAgentNamesItsSessionWhenTheNameLooksLikeOne() {
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"ad3e3291-7762-40a8-85d6-93bba0421692\"}").session())
                .contains("ad3e3291-7762-40a8-85d6-93bba0421692");
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"x; rm -rf /\"}").session()).isEmpty();
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"ad3e3291-7762-40a8-85d6-93bba0421692 x\"}").session()).isEmpty();
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"init\"}").session()).isEmpty();
    }

    @Test
    void onlyWhatTheAgentSaysOrDoesCountsAsWork() {
        assertThat(AgentEvents.read("{\"type\":\"assistant\",\"message\":{\"content\":[]}}").worked()).isTrue();
        assertThat(AgentEvents.read("{\"type\":\"system\",\"subtype\":\"init\"}").worked()).isFalse();
        assertThat(AgentEvents.read("{\"type\":\"result\",\"is_error\":true}").worked()).isFalse();
        assertThat(AgentEvents.read("No conversation found with session ID: x").worked()).isFalse();
    }
}
