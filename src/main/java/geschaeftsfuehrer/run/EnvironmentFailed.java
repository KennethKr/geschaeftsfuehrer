package geschaeftsfuehrer.run;

/** The run's own environment would not start. That is not the agent's doing, so it is not held against it. */
public class EnvironmentFailed extends DockerSandbox.SandboxFailed {

    EnvironmentFailed(String message) {
        super(message);
    }
}
