package geschaeftsfuehrer.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** The office's figures are drawn as grids in a script. A grid with a row too short draws a broken figure. */
class SpritesTest {

    static final Pattern FRAME = Pattern.compile("(\\w+): \\[\\s*((?:\"[^\"]*\",?\\s*)+)\\]");
    static final Pattern ROW = Pattern.compile("\"([^\"]*)\"");

    @Test
    void everyFrameIsSixteenAcrossAndTwentyFourDownInKnownColours() throws IOException {
        Map<String, List<String>> frames = frames();

        assertThat(frames).isNotEmpty();
        frames.forEach((name, rows) -> {
            assertThat(rows).as(name).hasSize(24);
            assertThat(rows).as(name).allSatisfy(row -> assertThat(row).as(name).matches("[.oshcdpbwe]{16}"));
        });
    }

    @Test
    void thereIsAFrameForEverythingAnAgentCanBeSeenDoing() throws IOException {
        assertThat(frames().keySet()).contains("front", "frontWalk1", "frontWalk2", "side", "sideWalk1", "sideWalk2",
                "back", "backWalk1", "backWalk2", "type1", "type2", "asleep", "slumped");
    }

    @Test
    void aFigureIsNeverAnEmptyGrid() throws IOException {
        frames().forEach((name, rows) ->
                assertThat(String.join("", rows).replace(".", "")).as(name).hasSizeGreaterThan(40));
    }

    private static Map<String, List<String>> frames() throws IOException {
        try (InputStream script = SpritesTest.class.getResourceAsStream("/static/office/sprites.js")) {
            assertThat(script).as("static/office/sprites.js").isNotNull();
            Matcher frame = FRAME.matcher(new String(script.readAllBytes(), StandardCharsets.UTF_8));
            Map<String, List<String>> frames = new LinkedHashMap<>();
            while (frame.find()) {
                frames.put(frame.group(1), ROW.matcher(frame.group(2)).results().map(row -> row.group(1)).toList());
            }
            return frames;
        }
    }
}
