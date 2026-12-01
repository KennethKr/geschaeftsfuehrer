package geschaeftsfuehrer.agent;

/**
 * A skill put to work in a project. A scheduled agent runs as a job on {@code repo} and
 * {@code branch} whenever {@code cron} comes round; a state agent works on the issues in
 * {@code boardColumn}. The fields of the other kind are null.
 *
 * @param eager     on a column: starts on the look that sees something happen, without waiting for quiet
 * @param remembers on a column: each run on an issue continues the conversation of the last
 * @param lastDueAt the latest scheduled moment already dealt with, as an ISO instant
 */
public record Agent(long id, long projectId, String name, long skillId, String skillName, String instructions, String model,
        String kind, Long repoId, String repo, String branch, String cron, String boardColumn, boolean enabled,
        int failures, String disabledReason, String lastDueAt, boolean eager, boolean remembers) {

    static final String SCHEDULE = "schedule";
    static final String STATE = "state";

    public boolean scheduled() {
        return SCHEDULE.equals(kind);
    }

    public AgentForm form() {
        return new AgentForm(name, skillId, instructions, model == null ? "" : model, kind, repoId,
                branch == null ? "" : branch, cron == null ? "" : cron, boardColumn == null ? "" : boardColumn, eager, remembers,
                java.util.List.of());
    }
}
