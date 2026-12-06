package geschaeftsfuehrer.run;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import geschaeftsfuehrer.run.DockerSandbox.SandboxFailed;

/**
 * The Linux VM every run happens in: Geschäftsführer's own Colima profile, apart from whatever
 * Docker the person uses for their own work. It sees only the data folder of the Mac, so an
 * agent that got out of its container would still find nothing else of the person's.
 *
 * <p>Colima is optional. Without it (an empty command), runs use whatever Docker the machine has,
 * and get no phone: only a VM Geschäftsführer controls can load the kernel module Android needs.
 */
public class Colima {

    static final String PROFILE = "geschaeftsfuehrer";

    /** Android's binder module, which the phones need. The VM's kernel ships it in an extra package. */
    private static final String ANDROID_MODULE = "sudo modprobe binder_linux devices=binder,hwbinder,vndbinder 2>/dev/null"
            + " || { sudo apt-get update -qq"
            + " && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq linux-modules-extra-$(uname -r)"
            + " && sudo modprobe binder_linux devices=binder,hwbinder,vndbinder; }";

    private final String colima;
    private final Path dataDir;
    private final int memoryGb;
    private final Path home;

    public Colima(String colima, Path dataDir, int memoryGb, Path home) {
        this.colima = colima;
        this.dataDir = dataDir.toAbsolutePath().normalize();
        this.memoryGb = memoryGb;
        this.home = home;
    }

    /** Whether runs can have a phone: only in Geschäftsführer's own VM. */
    public boolean canRunPhones() {
        return !colima.isBlank();
    }

    /** Starts the VM if it is not running, and makes sure Android's kernel module is loaded. */
    public synchronized void ensureRunning(Consumer<String> log) throws SandboxFailed {
        if (colima.isBlank()) {
            return;
        }
        if (!colima("status", line -> { }, "status", PROFILE)) {
            log.accept("Starting Geschäftsführer's Colima VM…");
            if (!colima("start", log, "start", PROFILE, "--activate=false", "--vm-type", "vz", "--cpus", "8",
                    "--memory", Integer.toString(memoryGb), "--disk", "100", "--mount", dataDir + ":w")) {
                throw new SandboxFailed("Geschäftsführer's Colima VM could not be started.");
            }
        }
        if (!colima("android module", log, "ssh", "-p", PROFILE, "--", "sh", "-c", ANDROID_MODULE)) {
            throw new SandboxFailed("The kernel module Android needs could not be loaded in Geschäftsführer's Colima VM.");
        }
    }

    /** Points docker at this VM, whatever the person's own docker is set to. */
    public Map<String, String> environment() {
        if (colima.isBlank()) {
            return Map.of();
        }
        return Map.of("DOCKER_HOST", "unix://" + home.resolve(".colima/" + PROFILE + "/docker.sock"));
    }

    private boolean colima(String step, Consumer<String> log, String... arguments) throws SandboxFailed {
        List<String> command = new ArrayList<>(List.of(colima));
        command.addAll(List.of(arguments));
        try {
            return Processes.run(command, Map.of(), null, log).ok();
        } catch (IOException e) {
            throw new SandboxFailed("Colima could not be started (" + step + "): " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxFailed("Colima was interrupted (" + step + ").");
        }
    }
}
