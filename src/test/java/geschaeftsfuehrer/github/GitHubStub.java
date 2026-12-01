package geschaeftsfuehrer.github;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

/** A stand-in for api.github.com on a loopback port, serving recorded responses. */
public final class GitHubStub implements AutoCloseable {

    /** {@code path} includes the query string. */
    public record Request(String method, String path, String authorization, String body) {

        public static Request get(String path, String authorization) {
            return new Request("GET", path, authorization, "");
        }
    }

    private record Response(int status, Map<String, String> headers, String body) {}

    private final HttpServer server;
    private final Map<String, Response> responses = new ConcurrentHashMap<>();
    private final Map<String, Response> byBody = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.atomic.AtomicInteger unchanged = new java.util.concurrent.atomic.AtomicInteger();

    public GitHubStub() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String method = exchange.getRequestMethod();
            String uri = exchange.getRequestURI().toString();
            requests.add(new Request(method, uri, exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            String sent = requests.get(requests.size() - 1).body();
            Response response = byBody.entrySet().stream()
                    .filter(rule -> rule.getKey().startsWith(method + " " + exchange.getRequestURI().getPath() + "#")
                            && sent.contains(rule.getKey().substring(rule.getKey().indexOf('#') + 1)))
                    .map(Map.Entry::getValue).findFirst().orElse(null);
            if (response == null) response = responses.getOrDefault(method + " " + uri,
                    responses.getOrDefault(method + " " + exchange.getRequestURI().getPath(),
                            new Response(404, Map.of(), "{\"message\":\"Not Found\"}")));
            // Like GitHub: a question that names the tag of the current answer gets "not modified" and no body.
            String tag = response.headers().get("ETag");
            if (response.status() == 200 && tag != null && tag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                unchanged.incrementAndGet();
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            Response answer = response;
            answer.headers().forEach(exchange.getResponseHeaders()::add);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Answers GETs of this path. A path with a query string only matches that exact query. */
    public GitHubStub respond(String path, int status, Map<String, String> headers, String body) {
        return respond("GET", path, status, headers, body);
    }

    public GitHubStub respond(String method, String path, int status, Map<String, String> headers, String body) {
        responses.put(method + " " + path, new Response(status, headers, body));
        return this;
    }

    /** Answers requests to this path whose body contains {@code needle}, ahead of any other answer for the path. */
    public GitHubStub respondToBody(String method, String path, String needle, int status, String body) {
        byBody.put(method + " " + path + "#" + needle, new Response(status, Map.of(), body));
        return this;
    }

    public GitHubStub respondWithFixture(String path, String fixture) {
        return respond(path, 200, Map.of(), fixture(fixture));
    }

    /** How many questions were answered "not modified". */
    public int unchanged() {
        return unchanged.get();
    }

    public List<Request> requests() {
        return requests;
    }

    public void reset() {
        responses.clear();
        byBody.clear();
        requests.clear();
    }

    public static String fixture(String name) {
        try (InputStream in = GitHubStub.class.getResourceAsStream("/github/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
