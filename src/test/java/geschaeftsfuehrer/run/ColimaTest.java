package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import geschaeftsfuehrer.run.DockerSandbox.SandboxFailed;

class ColimaTest {

    @TempDir
    Path temp;

    TestColima stand;
    Colima colima;
    final List<String> log = new ArrayList<>();

    @BeforeEach
    void colima() {
        stand = new TestColima(temp.resolve("colima"));
        colima = new Colima(stand.command(), temp.resolve("data"), 24, temp.resolve("home"));
    }

    @Test
    void aStoppedVmIsStartedWithOnlyTheDataFolderMountedAndTheMemoryItWasGiven() throws Exception {
        stand.flag("stopped");

        colima.ensureRunning(log::add);

        assertThat(stand.calls()).containsSubsequence(
                "status geschaeftsfuehrer",
                "start geschaeftsfuehrer --activate=false --vm-type vz --cpus 8 --memory 24 --disk 100 --mount "
                        + temp.resolve("data") + ":w");
        assertThat(log).contains("Starting Geschäftsführer's Colima VM…").contains("INFO starting colima");
    }

    @Test
    void aRunningVmIsNotStartedAgainButAndroidsKernelModuleIsMadeSure() throws Exception {
        colima.ensureRunning(log::add);

        assertThat(stand.calls()).noneMatch(call -> call.startsWith("start"));
        assertThat(stand.calls()).anyMatch(call -> call.startsWith("ssh -p geschaeftsfuehrer -- sh -c ")
                && call.contains("modprobe binder_linux devices=binder,hwbinder,vndbinder"));
    }

    @Test
    void aVmThatWillNotStartSaysSo() {
        stand.flag("stopped").flag("start-fails");

        assertThatThrownBy(() -> colima.ensureRunning(log::add))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("Colima VM could not be started");
        assertThat(log).contains("FATA disk full");
        assertThat(stand.calls()).noneMatch(call -> call.startsWith("ssh"));
    }

    @Test
    void aMissingKernelModuleSaysSo() {
        stand.flag("module-fails");

        assertThatThrownBy(() -> colima.ensureRunning(log::add))
                .isInstanceOf(SandboxFailed.class).hasMessageContaining("kernel module Android needs");
    }

    @Test
    void dockerIsPointedAtThisVmWhateverTheUsersOwnDockerIsSetTo() {
        assertThat(colima.environment())
                .containsEntry("DOCKER_HOST", "unix://" + temp.resolve("home/.colima/geschaeftsfuehrer/docker.sock"));
    }

    @Test
    void withoutColimaRunsUseWhateverDockerThereIsAndGetNoPhone() throws Exception {
        Colima none = new Colima("", temp.resolve("data"), 24, temp.resolve("home"));

        none.ensureRunning(log::add);

        assertThat(none.environment()).isEmpty();
        assertThat(none.canRunPhones()).isFalse();
        assertThat(colima.canRunPhones()).isTrue();
        assertThat(log).isEmpty();
    }
}
