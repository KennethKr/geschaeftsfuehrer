package geschaeftsfuehrer.web;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.json.JsonMapper;

/**
 * Tells open office pages who is where, the moment it changes. Once a second it works out the
 * scene for every office someone is looking at, and sends it only when it differs from what
 * was sent last. Nothing is worked out for an office nobody watches.
 */
@Component
public class OfficeFeed implements SmartLifecycle {

    private static final JsonMapper JSON = new JsonMapper();
    /** The building on the dashboard, among the projects' own offices. */
    private static final String BUILDING = "building";

    /** One kind of thing being watched: a project's office, or the building. */
    private static final class Channel {
        private final String event;
        private final Supplier<Object> scene;
        private final List<SseEmitter> watchers = new CopyOnWriteArrayList<>();
        private volatile String sent;

        private Channel(String event, Supplier<Object> scene) {
            this.event = event;
            this.scene = scene;
        }
    }

    private final Office office;
    private final Map<String, Channel> channels = new ConcurrentHashMap<>();

    OfficeFeed(Office office) {
        this.office = office;
    }

    /** A connection that hears who is where in one project's office: now, and whenever it changes. */
    SseEmitter ofProject(long projectId) {
        return join(channels.computeIfAbsent("project " + projectId,
                key -> new Channel("figures", () -> office.of(projectId))));
    }

    /** A connection that hears who is where on every floor of the building. */
    SseEmitter ofBuilding() {
        return join(channels.computeIfAbsent(BUILDING, key -> new Channel("floors", office::floors)));
    }

    /** Looks at every office someone is watching and tells them if something has changed. */
    @Scheduled(fixedDelayString = "${geschaeftsfuehrer.office.look-every}")
    public void look() {
        channels.values().removeIf(channel -> channel.watchers.isEmpty());
        for (Channel channel : channels.values()) {
            String now = JSON.writeValueAsString(channel.scene.get());
            if (!now.equals(channel.sent)) {
                channel.sent = now;
                channel.watchers.removeIf(watcher -> !told(watcher, channel.event, now));
            }
        }
    }

    private volatile boolean open;

    @Override
    public void start() {
        open = true;
    }

    /**
     * Lets go of everyone watching. An office page left open would otherwise keep the web server
     * waiting for its request to end, and stopping the app would take half a minute.
     */
    @Override
    public void stop() {
        open = false;
        channels.values().forEach(channel -> channel.watchers.forEach(SseEmitter::complete));
        channels.clear();
    }

    @Override
    public boolean isRunning() {
        return open;
    }

    /** Stopped before the web server starts waiting for requests to finish. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    private SseEmitter join(Channel channel) {
        SseEmitter watcher = new SseEmitter(0L);
        watcher.onCompletion(() -> channel.watchers.remove(watcher));
        watcher.onError(gone -> channel.watchers.remove(watcher));
        String now = JSON.writeValueAsString(channel.scene.get());
        channel.sent = now;
        if (told(watcher, channel.event, now)) {
            channel.watchers.add(watcher);
        }
        return watcher;
    }

    /** False when the watcher has gone away. */
    private static boolean told(SseEmitter watcher, String event, String scene) {
        try {
            watcher.send(SseEmitter.event().name(event).data(scene));
            return true;
        } catch (IOException | IllegalStateException gone) {
            return false;
        }
    }
}
