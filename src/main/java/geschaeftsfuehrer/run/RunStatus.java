package geschaeftsfuehrer.run;

public enum RunStatus {
    RUNNING("Running"),
    SUCCEEDED("Succeeded"),
    FAILED("Failed"),
    STOPPED("Stopped"),
    TIMED_OUT("Timed out"),
    /** Geschäftsführer itself went away while the run was in progress. */
    INTERRUPTED("Interrupted");

    private final String label;

    RunStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** How the status is stored. */
    public String stored() {
        return name().toLowerCase();
    }

    static RunStatus ofStored(String stored) {
        return valueOf(stored.toUpperCase());
    }
}
