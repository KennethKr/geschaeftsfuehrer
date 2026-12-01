package geschaeftsfuehrer.run;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the Claude CLI's stream-json output. Lines can arrive truncated or interleaved,
 * so an event that does not parse is skipped, and the outcome comes from the result
 * event's {@code is_error}, never from its wording or subtype. Plain text is passed on.
 */
public final class AgentEvents {

    private static final JsonMapper JSON = new JsonMapper();
    private static final List<String> TOOL_DETAILS =
            List.of("command", "file_path", "pattern", "url", "query", "skill", "description", "prompt");
    private static final int MAX_DETAIL = 120;
    private static final java.util.regex.Pattern SESSION = java.util.regex.Pattern.compile("[0-9a-fA-F-]{36}");

    private AgentEvents() {}

    public static AgentEvent read(String line) {
        String text = line.strip();
        if (text.isEmpty()) {
            return AgentEvent.NOTHING;
        }
        if (!text.startsWith("{")) {
            // Not an event at all: docker or the CLI saying why it could not start. Show it as it is.
            return new AgentEvent(List.of(text), Optional.empty());
        }
        return parsed(text).map(AgentEvents::read).orElse(AgentEvent.NOTHING);
    }

    /** The line as a JSON object, if it is one. */
    private static Optional<JsonNode> parsed(String line) {
        try {
            return Optional.ofNullable(JSON.readTree(line)).filter(JsonNode::isObject);
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private static AgentEvent read(JsonNode event) {
        return switch (text(event, "type")) {
            case "system" -> new AgentEvent(system(event), Optional.empty(), session(event), false);
            case "assistant" -> new AgentEvent(assistant(event.path("message").path("content")), Optional.empty(),
                    Optional.empty(), true);
            case "user" -> shown(toolFailures(event.path("message").path("content")));
            case "rate_limit_event" -> shown("rejected".equals(text(event.path("rate_limit_info"), "status"))
                    ? List.of("Claude usage limit reached.")
                    : List.of());
            case "result" -> result(event);
            default -> AgentEvent.NOTHING;
        };
    }

    /** The session's name, when the line says one that looks like one. It ends up on a command line. */
    private static Optional<String> session(JsonNode event) {
        return Optional.of(text(event, "session_id")).filter(name -> SESSION.matcher(name).matches());
    }

    private static List<String> system(JsonNode event) {
        return switch (text(event, "subtype")) {
            case "init" -> List.of("Agent started: " + text(event, "model")
                    + ", Claude Code " + text(event, "claude_code_version"));
            case "api_retry" -> List.of("API retry " + event.path("attempt").asInt(0) + " of "
                    + event.path("max_retries").asInt(0) + " (status " + event.path("error_status").asInt(0) + ")");
            default -> List.of();
        };
    }

    private static List<String> assistant(JsonNode content) {
        List<String> lines = new ArrayList<>();
        for (JsonNode part : content) {
            switch (text(part, "type")) {
                case "text" -> {
                    String said = text(part, "text").strip();
                    if (!said.isEmpty()) {
                        lines.add(said);
                    }
                }
                case "tool_use" -> lines.add("→ " + text(part, "name") + toolDetail(part.path("input")));
                default -> { }
            }
        }
        return lines;
    }

    private static String toolDetail(JsonNode input) {
        for (String field : TOOL_DETAILS) {
            String value = text(input, field).strip();
            if (!value.isEmpty()) {
                return ": " + shortened(value);
            }
        }
        return "";
    }

    private static List<String> toolFailures(JsonNode content) {
        List<String> lines = new ArrayList<>();
        for (JsonNode part : content) {
            if ("tool_result".equals(text(part, "type")) && part.path("is_error").asBoolean(false)) {
                JsonNode output = part.path("content");
                String said = output.isArray() ? text(output.path(0), "text") : output.asString("");
                lines.add("✗ " + shortened(said.strip()));
            }
        }
        return lines;
    }

    private static AgentEvent result(JsonNode event) {
        long seconds = event.path("duration_ms").asLong(0) / 1000;
        String duration = seconds < 60 ? seconds + "s" : seconds / 60 + "m " + seconds % 60 + "s";
        return new AgentEvent(
                List.of("Finished in " + duration + " after " + event.path("num_turns").asInt(0) + " turns."),
                Optional.of(new AgentEvent.Outcome(!event.path("is_error").asBoolean(true), text(event, "result"))));
    }

    /** The first line, cut to a readable length. */
    private static String shortened(String value) {
        String first = value.lines().findFirst().orElse("");
        boolean cut = first.length() > MAX_DETAIL || !first.equals(value);
        return (first.length() > MAX_DETAIL ? first.substring(0, MAX_DETAIL) : first) + (cut ? " …" : "");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : "";
    }

    private static AgentEvent shown(List<String> lines) {
        return lines.isEmpty() ? AgentEvent.NOTHING : new AgentEvent(lines, Optional.empty());
    }
}
