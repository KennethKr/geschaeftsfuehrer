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

    public record Request(String path, String authorization) {}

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
            String path = exchange.getRequestURI().getPath();
            requests.add(new Request(path, exchange.getRequestHeaders().getFirst("Authorization")));
            Response response = responses.getOrDefault(path, new Response(404, Map.of(), "{\"message\":\"Not Found\"}"));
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

    public GitHubStub respond(String path, int status, Map<String, String> headers, String body) {
        responses.put(path, new Response(status, headers, body));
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
