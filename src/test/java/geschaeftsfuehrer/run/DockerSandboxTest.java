package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import geschaeftsfuehrer.run.DockerSandbox.End;
import geschaeftsfuehrer.run.DockerSandbox.Exit;
import geschaeftsfuehrer.run.DockerSandbox.Job;
import geschaeftsfuehrer.run.DockerSandbox.Limits;
import geschaeftsfuehrer.run.DockerSandbox.SandboxFailed;

class DockerSandboxTest {

    static final Limits GENEROUS = new Limits(Duration.ofSeconds(30), Duration.ofSeconds(30), Duration.ofSeconds(1));
    static final String TOKEN = "sk-ant-oat01-test-claude-token";

    @TempDir
    Path temp;

    TestDocker docker;
    TestColima colima;
    Job job;
    final List<String> printed = new ArrayList<>();

    @BeforeEach
    void job() throws Exception {
        docker = new TestDocker(temp.resolve("docker"));
        colima = new TestColima(temp.resolve("colima"));
        job = new Job(7, DockerSandbox.DEFAULT_IMAGE,
                Files.createDirectories(temp.resolve("run/repo")),
                Files.createDirectories(temp.resolve("run/input")),
                Files.createDirectories(temp.resolve("run/skills")),
                Files.createDirectories(temp.resolve("run/issues")), null, "Geschäftsführer", "geschaeftsfuehrer@users.noreply.github.com", null, false);
    }

    DockerSandbox sandbox(Limits limits) {
        return new DockerSandbox(docker.command(), temp.resolve("data"), () -> Optional.of(TOKEN), limits, vm());
    }

    Colima vm() {
        return new Colima(colima.command(), temp.resolve("data"), 24, temp.resolve("home"));
    }

    // --- Running ---

    @Test
    void everyDockerCallGoesToGeschaeftsfuehrersOwnVm() throws Exception {
        DockerSandbox sandbox = sandbox(GENEROUS);

        sandbox.ensureImage(null, printed::add);
        sandbox.ensureNetwork(7, printed::add);
        sandbox.run(job, printed::add, () -> false);

        assertThat(docker.hosts()).isNotEmpty()
                .allMatch(host -> host.equals("unix://" + temp.resolve("home/.colima/geschaeftsfuehrer/docker.sock")));
    }

    @Test
    void theVmIsMadeReadyBeforeAnythingElse() throws Exception {
        colima.flag("stopped");

        sandbox(GENEROUS).ensureEngine(printed::add);

        assertThat(colima.calls()).anyMatch(call -> call.startsWith("start geschaeftsfuehrer"));
    }

    @Test
    void handsOverEveryLineTheAgentPrintsAndItsExitCode() throws Exception {
        docker.stream("stream-success.jsonl");

        Exit exit = sandbox(GENEROUS).run(job, printed::add, () -> false);

        assertThat(exit).isEqualTo(new Exit(End.EXITED, 0));
        assertThat(printed).isEqualTo(AgentEventsTest.lines("stream-success.jsonl"));
    }

    @Test
    void aFailingContainerReportsItsExitCode() throws Exception {
        docker.agent("echo boom; exit 3");

        assertThat(sandbox(GENEROUS).run(job, printed::add, () -> false)).isEqualTo(new Exit(End.EXITED, 3));
        assertThat(printed).containsExactly("boom");
    }

    @Test
    void theClaudeTokenReachesTheContainerThroughTheEnvironmentNeverTheCommandLine() throws Exception {
        sandbox(GENEROUS).run(job, printed::add, () -> false);

        assertThat(docker.tokenSeenByContainer()).isEqualTo(TOKEN);
        assertThat(docker.calls()).noneMatch(call -> call.contains(TOKEN));
        assertThat(String.join(" ", DockerSandbox.runCommand("docker", job))).doesNotContain(TOKEN);
    }

    @Test
    void theContainerGetsTheCloneThePromptAndTheSkillsAndNoGitHubCredentials() {
        List<String> command = DockerSandbox.runCommand("docker", job);

        assertThat(command).containsSubsequence("docker", "run", "--rm", "--name", "geschaeftsfuehrer-run-7");
        assertThat(command).containsSubsequence("--network", "geschaeftsfuehrer-run-7");
        assertThat(command).containsSubsequence("--volume", job.repo() + ":/repo");
        assertThat(command).containsSubsequence("--volume", job.input() + ":/geschaeftsfuehrer:ro");
        assertThat(command).containsSubsequence("--volume", job.skills() + ":/home/agent/.claude/skills:ro");
        assertThat(command).containsSubsequence("--volume", job.issues() + ":/geschaeftsfuehrer-issues");
        assertThat(command).containsSubsequence("--env", "CLAUDE_CODE_OAUTH_TOKEN");
        assertThat(command).containsSubsequence("--env", "CLAUDE_CODE_DISABLE_BACKGROUND_TASKS=1");
        assertThat(command).containsSubsequence(DockerSandbox.DEFAULT_IMAGE, "sh", "-c");
        assertThat(command).noneMatch(part -> part.contains("GH_TOKEN") || part.contains("GITHUB"));
        assertThat(command).doesNotContain("--privileged", "-t", "-i");
    }

    @Test
    void aChosenModelReachesTheAgentThroughTheEnvironmentAndNoChoiceLeavesItToTheCli() {
        Job onHaiku = new Job(7, job.image(), job.repo(), job.input(), job.skills(), job.issues(), "haiku", "Geschäftsführer", "s@example.com", null, false);

        assertThat(DockerSandbox.runCommand("docker", onHaiku)).containsSubsequence("--env", "ANTHROPIC_MODEL=haiku");
        assertThat(DockerSandbox.runCommand("docker", onHaiku).getLast()).doesNotContain("haiku");
        assertThat(DockerSandbox.runCommand("docker", job)).noneMatch(part -> part.contains("ANTHROPIC_MODEL"));
    }

    @Test
    void aConversationIsKeptInItsOwnFolderAndTheSessionToContinueGoesThroughTheEnvironment() {
        Job starting = new Job(7, job.image(), job.repo(), job.input(), job.skills(), job.issues(), null, "Geschäftsführer",
                "s@example.com", new DockerSandbox.Conversation(temp.resolve("sessions/3"), null), false);
        Job continuing = new Job(7, job.image(), job.repo(), job.input(), job.skills(), job.issues(), null, "Geschäftsführer",
                "s@example.com", new DockerSandbox.Conversation(temp.resolve("sessions/3"), "abc-123"), false);

        assertThat(DockerSandbox.runCommand("docker", starting))
                .containsSubsequence("--volume", temp.resolve("sessions/3") + ":/home/agent/.claude/projects")
                .noneMatch(part -> part.startsWith("GESCHAEFTSFUEHRER_RESUME"));
        assertThat(DockerSandbox.runCommand("docker", continuing))
                .containsSubsequence("--volume", temp.resolve("sessions/3") + ":/home/agent/.claude/projects")
                .containsSubsequence("--env", "GESCHAEFTSFUEHRER_RESUME=abc-123");
        assertThat(DockerSandbox.runCommand("docker", continuing).getLast())
                .contains("${GESCHAEFTSFUEHRER_RESUME:+--resume \"$GESCHAEFTSFUEHRER_RESUME\"}").doesNotContain("abc-123");
        assertThat(DockerSandbox.runCommand("docker", job))
                .noneMatch(part -> part.contains(".claude/projects") || part.startsWith("GESCHAEFTSFUEHRER_RESUME"));
    }

    @Test
    void theAgentsCommitsCarryTheNameOfWhoeverTheRunActsAs() {
        Job asBot = new Job(7, job.image(), job.repo(), job.input(), job.skills(), job.issues(), null,
                "geschaeftsfuehrer-acme[bot]", "55555+geschaeftsfuehrer-acme[bot]@users.noreply.github.com", null, false);

        assertThat(DockerSandbox.runCommand("docker", asBot))
                .containsSubsequence("--env", "GIT_AUTHOR_NAME=geschaeftsfuehrer-acme[bot]")
                .containsSubsequence("--env", "GIT_AUTHOR_EMAIL=55555+geschaeftsfuehrer-acme[bot]@users.noreply.github.com")
                .containsSubsequence("--env", "GIT_COMMITTER_NAME=geschaeftsfuehrer-acme[bot]")
                .containsSubsequence("--env", "GIT_COMMITTER_EMAIL=55555+geschaeftsfuehrer-acme[bot]@users.noreply.github.com");
        assertThat(DockerSandbox.runCommand("docker", job)).containsSubsequence("--env", "GIT_AUTHOR_NAME=Geschäftsführer");
    }

    @Test
    void theAgentRunsHeadlessWithoutPromptsOrToolsThatWaitForAResume() {
        String agent = DockerSandbox.runCommand("docker", job).getLast();

        assertThat(agent)
                .startsWith("exec claude -p ")
                .contains("--output-format stream-json --verbose")
                .contains("--dangerously-skip-permissions")
                .contains("--disallowed-tools ScheduleWakeup CronCreate CronDelete CronList")
                .endsWith("< /geschaeftsfuehrer/prompt.md");
    }

    @Test
    void theStandInRefusesRelativeFoldersLikeRealDockerDoes() throws Exception {
        Job relative = new Job(7, DockerSandbox.DEFAULT_IMAGE, Path.of("data/runs/7/repo"), job.input(), job.skills(), job.issues(), null, "Geschäftsführer", "s@example.com", null, false);

        Exit exit = sandbox(GENEROUS).run(relative, printed::add, () -> false);

        assertThat(exit).isEqualTo(new Exit(End.EXITED, 125));
        assertThat(printed).singleElement().asString().contains("use absolute path");
    }

    @Test
    void withoutAClaudeTokenNothingIsStarted() {
        DockerSandbox tokenless = new DockerSandbox(docker.command(), temp.resolve("data"), Optional::empty, GENEROUS, vm());

        assertThatThrownBy(() -> tokenless.run(job, printed::add, () -> false))
                .isInstanceOf(SandboxFailed.class)
                .hasMessageContaining("No Claude token")
                .hasMessageContaining("claude setup-token")
                .hasMessageContaining("security add-generic-password -U -s geschaeftsfuehrer-claude");
        assertThat(docker.calls()).isEmpty();
    }

    @Test
    void aMissingDockerCommandIsReported() {
        DockerSandbox noDocker = new DockerSandbox(temp.resolve("no-such-docker").toString(), temp.resolve("data"),
                () -> Optional.of(TOKEN), GENEROUS, vm());

        assertThatThrownBy(() -> noDocker.run(job, printed::add, () -> false))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("Docker could not be started");
        assertThatThrownBy(() -> noDocker.ensureImage(null, printed::add))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("Docker could not be started");
    }

    // --- Stopping ---

    static final String UNTIL_STOPPED = "echo working; while [ ! -f \"$D/stop-requested\" ]; do sleep 0.02; done; exit 143";

    @Test
    void stopsTheContainerWhenAsked() throws Exception {
        docker.agent(UNTIL_STOPPED);

        Exit exit = sandbox(GENEROUS).run(job, printed::add, () -> printed.contains("working"));

        assertThat(exit).isEqualTo(new Exit(End.STOPPED, 143));
        assertThat(docker.calls()).contains("stop --time 10 geschaeftsfuehrer-run-7");
    }

    @Test
    void stopsARunThatTakesTooLong() throws Exception {
        docker.agent("while [ ! -f \"$D/stop-requested\" ]; do echo still going; sleep 0.02; done; exit 143");

        Exit exit = sandbox(new Limits(Duration.ofMillis(300), Duration.ofSeconds(30))).run(job, printed::add, () -> false);

        assertThat(exit.end()).isEqualTo(End.TIMED_OUT);
        assertThat(docker.calls()).containsOnlyOnce("stop --time 10 geschaeftsfuehrer-run-7");
    }

    @Test
    void stopsARunThatHasGoneSilent() throws Exception {
        docker.agent(UNTIL_STOPPED);

        Exit exit = sandbox(new Limits(Duration.ofSeconds(30), Duration.ofMillis(300))).run(job, printed::add, () -> false);

        assertThat(exit.end()).isEqualTo(End.WENT_SILENT);
        assertThat(docker.calls()).containsOnlyOnce("stop --time 10 geschaeftsfuehrer-run-7");
    }

    @Test
    void aRunThatKeepsTalkingIsNotSilent() throws Exception {
        docker.agent("for i in 1 2 3 4 5 6 7 8; do echo tick; sleep 0.1; done");

        Exit exit = sandbox(new Limits(Duration.ofSeconds(30), Duration.ofMillis(400))).run(job, printed::add, () -> false);

        assertThat(exit).isEqualTo(new Exit(End.EXITED, 0));
        assertThat(printed).hasSize(8);
    }

    // --- Image ---

    @Test
    void anImageThatExistsIsNotRebuilt() throws Exception {
        assertThat(sandbox(GENEROUS).ensureImage(null, printed::add)).isEqualTo(DockerSandbox.DEFAULT_IMAGE);

        assertThat(docker.calls()).containsExactly("image inspect " + DockerSandbox.DEFAULT_IMAGE);
        assertThat(printed).isEmpty();
    }

    @Test
    void theAgentsToolsAreBuiltOnTheDefaultBaseWhenARepoNamesNone() throws Exception {
        docker.flag("image-missing");

        sandbox(GENEROUS).ensureImage(null, printed::add);

        Path context = temp.resolve("data/agent-image");
        assertThat(docker.calls()).containsExactly("image inspect " + DockerSandbox.DEFAULT_IMAGE,
                "build --pull --build-arg BASE=" + DockerSandbox.DEFAULT_BASE + " --tag " + DockerSandbox.DEFAULT_IMAGE
                        + " " + context);
        assertThat(Files.readString(context.resolve("Dockerfile")))
                .contains("ARG BASE=" + DockerSandbox.DEFAULT_BASE + "\nFROM ${BASE}")
                .contains("@anthropic-ai/claude-code@").contains("USER 1000").contains("/home/agent/.claude/skills")
                .contains("unclebob/crapper@").contains("unclebob/dryer@").contains("unclebob/mutator@")
                .contains("needs a Debian or Ubuntu based image")
                // toolchains that write into their own folders must find them writable as the agent
                .contains("\"$FLUTTER_ROOT\"").contains("\"$ANDROID_HOME\"").contains("\"$CARGO_HOME\"")
                .contains("chown -R 1000 \"$home\"");
        assertThat(printed).containsExactly("Building the agent's image on " + DockerSandbox.DEFAULT_BASE
                + " (first run on this base only)…", "Step 1/1 : FROM fake");
    }

    @Test
    void theAgentsToolsAreBuiltOnTheBaseImageARepoNames() throws Exception {
        docker.flag("image-missing");

        String image = sandbox(GENEROUS).ensureImage("maven:3-eclipse-temurin-21", printed::add);

        assertThat(image).isEqualTo(DockerSandbox.image("maven:3-eclipse-temurin-21")).isNotEqualTo(DockerSandbox.DEFAULT_IMAGE);
        assertThat(docker.calls()).containsExactly("image inspect " + image,
                "build --pull --build-arg BASE=maven:3-eclipse-temurin-21 --tag " + image + " " + temp.resolve("data/agent-image"));
    }

    @Test
    void aFailedBuildStopsTheRunAndSaysWhatABaseImageMustBe() {
        docker.flag("image-missing").flag("build-fails");

        assertThatThrownBy(() -> sandbox(GENEROUS).ensureImage("golang:1-alpine", printed::add))
                .isInstanceOf(SandboxFailed.class).hasMessage("Building the agent's image on golang:1-alpine failed."
                        + " A base image must exist and be Debian or Ubuntu based.");
    }

    @Test
    void anImageIsNamedAfterTheRecipeAndItsBaseSoAChangeToEitherIsBuiltAfresh() {
        assertThat(DockerSandbox.DEFAULT_IMAGE).matches("geschaeftsfuehrer-agent:[0-9a-f]{12}")
                .isEqualTo(DockerSandbox.image(null)).isEqualTo(DockerSandbox.image(DockerSandbox.DEFAULT_BASE));
        assertThat(DockerSandbox.image("golang:1")).matches("geschaeftsfuehrer-agent:[0-9a-f]{12}")
                .isEqualTo(DockerSandbox.image("golang:1")).isNotEqualTo(DockerSandbox.image("golang:1.27"));
    }

    @Test
    void forgettingAnImageRemovesItSoTheNextRunBuildsItOnAFreshBase() {
        sandbox(GENEROUS).forgetImage("golang:1");

        assertThat(docker.calls()).containsExactly("image rm " + DockerSandbox.image("golang:1"));
    }

    // --- The phone ---

    @Test
    void aRunsPhoneSitsOnItsNetworkAsPhoneAndOnlyItsRunsKeyMayDriveIt() throws Exception {
        Path key = Files.writeString(temp.resolve("adbkey.pub"), "KEY geschaeftsfuehrer\n");

        sandbox(GENEROUS).startPhone(7, key, printed::add);

        assertThat(docker.calls()).anyMatch(call -> call.equals("run --detach --name geschaeftsfuehrer-run-7-phone"
                + " --network geschaeftsfuehrer-run-7 --network-alias phone --privileged"
                + " --volume /dev/null:/system/xbin/su:ro --volume " + key + ":/data/misc/adb/adb_keys:ro "
                + DockerSandbox.PHONE_IMAGE + " ro.debuggable=0 ro.secure=1 androidboot.redroid_width=1080 androidboot.redroid_height=2400 androidboot.redroid_dpi=420"));
        assertThat(docker.calls()).contains("exec geschaeftsfuehrer-run-7-phone /system/bin/getprop sys.boot_completed");
        assertThat(printed).contains("Starting the run's phone…", "The phone is up.");
    }

    @Test
    void aPhoneThatWillNotStartOrBootSaysSoAndIsRemoved() {
        Path key = temp.resolve("adbkey.pub");
        docker.flag("phone-never-boots");

        assertThatThrownBy(() -> sandbox(GENEROUS).startPhone(7, key, printed::add))
                .isInstanceOf(EnvironmentFailed.class).hasMessageContaining("The phone did not finish starting");
        assertThat(docker.calls()).contains("rm --force geschaeftsfuehrer-run-7-phone");

        docker.reset();
        docker.flag("phone-fails");
        assertThatThrownBy(() -> sandbox(GENEROUS).startPhone(7, key, printed::add))
                .isInstanceOf(EnvironmentFailed.class).hasMessageContaining("The phone could not be started");
    }

    @Test
    void anAgentWithAPhoneIsToldWhereItIsAndGetsItsRunsKey() {
        Job withPhone = new Job(job.runId(), job.image(), job.repo(), job.input(), job.skills(), job.issues(), null,
                job.authorName(), job.authorEmail(), null, true);

        assertThat(DockerSandbox.runCommand("docker", withPhone)).containsSubsequence(
                "--env", "ANDROID_SERIAL=phone:5555", "--env", "ADB_VENDOR_KEYS=/geschaeftsfuehrer/adbkey");
        assertThat(DockerSandbox.runCommand("docker", job)).noneMatch(part -> part.startsWith("ANDROID_SERIAL"));
    }

    @Test
    void tearingARunDownRemovesItsPhoneBeforeItsNetwork() throws Exception {
        sandbox(GENEROUS).removeNetwork(7);

        assertThat(docker.calls()).containsExactly("rm --force geschaeftsfuehrer-run-7-phone",
                "network rm geschaeftsfuehrer-run-7");
    }

    // --- Network ---

    @Test
    void eachRunGetsANetworkOfItsOwnWhoseBridgeNameFitsLinux() throws Exception {
        sandbox(GENEROUS).ensureNetwork(123456789, printed::add);

        // Linux allows an interface name 15 characters; Docker answers "numerical result out of range" beyond that.
        assertThat(docker.calls()).contains("network create geschaeftsfuehrer-run-123456789 --driver bridge"
                + " --opt com.docker.network.bridge.name=gf-run123456789");
        assertThat("gf-run123456789").hasSizeLessThanOrEqualTo(15);
    }

    @Test
    void theAgentRunsOnItsRunsNetwork() {
        assertThat(DockerSandbox.runCommand("docker", job)).containsSubsequence("--network", "geschaeftsfuehrer-run-7");
    }

    @Test
    void theFirewallIsAppliedBeforeEveryRun() throws Exception {
        sandbox(GENEROUS).ensureNetwork(7, printed::add);

        // The firewall script spans several lines of the call log.
        assertThat(docker.calls()).filteredOn(call -> call.startsWith("network ") || call.startsWith("run ")).hasSize(2);
        assertThat(docker.calls().get(1))
                .startsWith("run --rm --network host --privileged --cap-add NET_ADMIN alpine:3 sh -ec ");
    }

    @Test
    void theFirewallDropsPrivateRangesForEveryRunsNetworkButLetsARunsContainersTalk() {
        // Traffic between two runs' networks is dropped by Docker itself, which keeps networks apart.
        assertThat(DockerSandbox.FIREWALL).containsSubsequence(
                "-o gf-run+ -j RETURN",
                "-d 10.0.0.0/8 -j DROP",
                "-d 172.16.0.0/12 -j DROP",
                "-d 192.168.0.0/16 -j DROP",
                "-d 169.254.0.0/16 -j DROP",
                "-I DOCKER-USER -i gf-run+ -j GESCHAEFTSFUEHRER-SANDBOX");
    }

    @Test
    void aNetworkThatCannotBeCreatedStopsTheRun() {
        docker.flag("network-fails");

        assertThatThrownBy(() -> sandbox(GENEROUS).ensureNetwork(7, printed::add))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("Creating the run's network failed");
    }

    @Test
    void withoutTheFirewallNoRunIsStarted() {
        docker.flag("firewall-fails");

        assertThatThrownBy(() -> sandbox(GENEROUS).ensureNetwork(7, printed::add))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("Blocking private networks");
        assertThat(docker.calls()).contains("network rm geschaeftsfuehrer-run-7");
    }
}
