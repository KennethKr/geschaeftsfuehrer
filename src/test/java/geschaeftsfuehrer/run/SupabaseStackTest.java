package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupabaseStackTest {

    static final String CONFIG = """
            project_id = "butikkpuls"

            [api]
            enabled = true
            port = 55321

            [db]
            port = 55322
            shadow_port = 55320

            [auth.sms.twilio]
            auth_token = "env(SUPABASE_AUTH_SMS_TWILIO_AUTH_TOKEN)"

            [analytics]
            port = 55327
            """;

    @TempDir
    Path temp;

    TestSupabase stand;
    TestDocker docker;
    SupabaseStack stack;
    Path checkout;
    final List<String> log = new ArrayList<>();

    @BeforeEach
    void stack() throws Exception {
        stand = new TestSupabase(temp.resolve("supabase-cli"));
        docker = new TestDocker(temp.resolve("docker"));
        stack = new SupabaseStack(stand.command(), docker.command(),
                new Colima("colima", temp.resolve("data"), 24, temp.resolve("home")));
        checkout = temp.resolve("run/repo");
        Files.createDirectories(checkout.resolve("supabase/migrations"));
        Files.createDirectories(checkout.resolve("supabase/functions"));
        Files.writeString(checkout.resolve("supabase/seed.sql"), "select 1;\n");
        Files.writeString(checkout.resolve("supabase/config.toml"), "project_id = \"changed-by-an-agent\"\n");
    }

    @Test
    void theRunsStackTakesTheConfigOnTheDefaultBranchUnderAProjectNameAndPortsOfItsOwn() {
        String seven = SupabaseStack.config(CONFIG, 7);
        String eight = SupabaseStack.config(CONFIG, 8);

        assertThat(seven).contains("project_id = \"gf-run-7\"").doesNotContain("55321").doesNotContain("55322")
                .contains("auth_token = \"env(SUPABASE_AUTH_SMS_TWILIO_AUTH_TOKEN)\"");
        assertThat(ports(seven)).hasSize(4).doesNotHaveDuplicates().allMatch(port -> port >= 30000 && port < 40000);
        assertThat(ports(seven)).doesNotContainAnyElementsOf(ports(eight));
    }

    @Test
    void theStacksFolderHasTheDefaultBranchsConfigAndTheRunsOwnMigrationsSeedAndFunctions() throws Exception {
        Path project = stack.prepare(7, temp.resolve("run"), checkout, CONFIG);

        assertThat(Files.readString(project.resolve("supabase/config.toml"))).contains("project_id = \"gf-run-7\"");
        for (String entry : List.of("migrations", "functions", "seed.sql")) {
            assertThat(Files.readSymbolicLink(project.resolve("supabase").resolve(entry)))
                    .isEqualTo(checkout.resolve("supabase").resolve(entry));
        }
    }

    @Test
    void startsOnTheRunsNetworkWithoutTheToolsNobodyLooksAtAndWithAnEmptyEnvironment() throws Exception {
        Path project = stack.prepare(7, temp.resolve("run"), checkout, CONFIG);

        SupabaseStack.Started started = stack.start(7, project, log::add);

        assertThat(stand.calls().get(0)).isEqualTo("start --workdir " + project + " --network-id geschaeftsfuehrer-run-7"
                + " --exclude studio,mailpit,logflare,vector,imgproxy,supavisor,postgres-meta");
        // config.toml can read the environment, and an agent can edit what the stack is started from,
        // so the CLI gets nothing of Geschäftsführer's environment: no tokens.
        assertThat(stand.environment().split(" ")).containsOnly("DOCKER_HOST", "HOME", "PATH", "PWD", "SHLVL", "_");
        // By address, not by name: the phone does not use Docker's names.
        assertThat(docker.calls()).contains("inspect --format {{with index .NetworkSettings.Networks \"geschaeftsfuehrer-run-7\"}}"
                + "{{.IPAddress}}{{end}} supabase_kong_gf-run-7");
        assertThat(started).isEqualTo(new SupabaseStack.Started("http://172.18.0.3:8000", "anon-key-for-tests",
                "postgresql://postgres:postgres@supabase_db_gf-run-7:5432/postgres"));
        assertThat(log).contains("Starting the run's database…", "The database is up.");
    }

    @Test
    void aStackThatWillNotStartSaysSoAndIsStopped() throws Exception {
        Path project = stack.prepare(7, temp.resolve("run"), checkout, CONFIG);
        stand.flag("start-fails");

        assertThatThrownBy(() -> stack.start(7, project, log::add))
                .isInstanceOf(EnvironmentFailed.class).hasMessageContaining("The database could not be started");
        assertThat(log).contains("failed to start postgres");
        assertThat(stand.calls()).contains("stop --workdir " + project + " --no-backup");
    }

    @Test
    void stoppingThrowsTheDataAway() throws Exception {
        Path project = stack.prepare(7, temp.resolve("run"), checkout, CONFIG);

        stack.stop(project);

        assertThat(stand.calls()).containsExactly("stop --workdir " + project + " --no-backup");
    }

    private static List<Integer> ports(String config) {
        return config.lines().filter(line -> line.matches("\\s*\\w*port = \\d+"))
                .map(line -> Integer.parseInt(line.replaceAll("\\D", ""))).toList();
    }

    @Test
    void theCliIsFoundOnTheDaemonsOwnPath() {
        assertThat(SupabaseStack.path()).isEqualTo(System.getenv("PATH"));
    }
}
