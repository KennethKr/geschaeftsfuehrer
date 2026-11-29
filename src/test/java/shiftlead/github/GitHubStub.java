package shiftlead.github;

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
    private final List<Request> requests = new CopyOnWriteArrayList<>();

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
            Response response = responses.getOrDefault(method + " " + uri,
                    responses.getOrDefault(method + " " + exchange.getRequestURI().getPath(),
                            new Response(404, Map.of(), "{\"message\":\"Not Found\"}")));
            response.headers().forEach(exchange.getResponseHeaders()::add);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(response.status(), body.length);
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

    public GitHubStub respondWithFixture(String path, String fixture) {
        return respond(path, 200, Map.of(), fixture(fixture));
    }

    public List<Request> requests() {
        return requests;
    }

    public void reset() {
        responses.clear();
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
