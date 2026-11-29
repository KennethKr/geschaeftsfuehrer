package shiftlead;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SkeletonTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void dataDir(DynamicPropertyRegistry registry) {
        // A directory that does not exist yet: the app has to create it.
        registry.add("shiftlead.data-dir", () -> tempDir.resolve("data").toString());
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void noProjects() {
        jdbc.sql("delete from project").update();
    }

    @Test
    void homePageListsProjectsStoredInTheDatabase() throws Exception {
        assertThat(get("/").body()).contains("Shiftlead").contains("No projects yet");

        jdbc.sql("insert into project (name) values (?)").param("acme-shop").update();

        HttpResponse<String> response = get("/");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("acme-shop").doesNotContain("No projects yet");
    }

    @Test
    void stateLivesInOneSqliteFileUnderTheDataDir() {
        assertThat(Files.isRegularFile(tempDir.resolve("data/shiftlead.db"))).isTrue();
    }

    @Test
    void projectNamesAreUnique() {
        jdbc.sql("insert into project (name) values ('twice')").update();

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataAccessException.class,
                () -> jdbc.sql("insert into project (name) values ('twice')").update());
    }

    @Test
    void foreignKeysAreEnforced() {
        assertThat(jdbc.sql("pragma foreign_keys").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void serverIsNotReachableFromTheNetwork() throws Exception {
        List<InetAddress> external = Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .flatMap(NetworkInterface::inetAddresses)
                .filter(address -> !address.isLoopbackAddress())
                .toList();

        assertThat(canConnect(InetAddress.getLoopbackAddress())).isTrue();
        assertThat(external).noneMatch(this::canConnect);
    }

    private boolean canConnect(InetAddress address) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}
