package shiftlead;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import shiftlead.run.ModelName;

/** An agent as a person typed it. Check {@link #problems} before trusting it. Empty strings mean "none". */
record AgentForm(String name, Long skillId, String instructions, String model, String kind, Long repoId,
        String branch, String cron, String boardColumn) {

    static final AgentForm EMPTY = new AgentForm("", null, "", "", Agent.SCHEDULE, null, "", "", "");

    /** Branch names git accepts, and never anything git would read as an option. */
    static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,200}");
    private static final int MAX_NAME = 100;
    private static final int MAX_INSTRUCTIONS = 10_000;

    /**
     * What an agent may refer to in its project.
     *
     * @param columns the board's columns, or empty when the project has no board to read them from
     */
    record Choices(Set<Long> skills, Set<Long> repos, Optional<List<String>> columns) {}

    AgentForm {
        name = name.strip();
        instructions = instructions.replace("\r\n", "\n").strip();
        model = model.strip();
        kind = kind.strip();
        branch = branch.strip();
        cron = cron.strip();
        boardColumn = boardColumn.strip();
    }

    public boolean scheduled() {
        return Agent.SCHEDULE.equals(kind);
    }

    /** What is wrong, by field. Empty when the agent can be saved. */
    Map<String, String> problems(Choices choices) {
        Map<String, String> problems = commonProblems(choices);
        if (scheduled()) {
            scheduleProblems(choices, problems);
        } else if (Agent.STATE.equals(kind)) {
            columnProblem(choices).ifPresent(problem -> problems.put("boardColumn", problem));
        } else {
            problems.put("kind", "Choose when the agent works.");
        }
        return problems;
    }

    /** What every agent needs, whenever it works. */
    private Map<String, String> commonProblems(Choices choices) {
        Map<String, String> problems = new LinkedHashMap<>();
        if (name.isEmpty() || name.length() > MAX_NAME) {
            problems.put("name", "An agent needs a name of at most " + MAX_NAME + " characters.");
        }
        if (skillId == null || !choices.skills().contains(skillId)) {
            problems.put("skill", "Choose a skill.");
        }
        if (instructions.length() > MAX_INSTRUCTIONS) {
            problems.put("instructions", "Extra instructions can be at most " + MAX_INSTRUCTIONS + " characters.");
        }
        if (!model.isEmpty() && !ModelName.valid(model)) {
            problems.put("model", ModelName.PROBLEM);
        }
        return problems;
    }

    private void scheduleProblems(Choices choices, Map<String, String> problems) {
        if (repoId == null || !choices.repos().contains(repoId)) {
            problems.put("repo", "Choose one of this project's repos.");
        }
        if (!branch.isEmpty() && (!BRANCH.matcher(branch).matches() || branch.contains(".."))) {
            problems.put("branch", "That does not look like a branch name.");
        }
        if (AgentSchedule.parse(cron).isEmpty()) {
            problems.put("cron", "Enter a schedule as five cron fields, such as 0 6 * * 1, or a shortcut such as @daily.");
        }
    }

    private Optional<String> columnProblem(Choices choices) {
        if (choices.columns().isEmpty()) {
            return Optional.of("Connect a board on the project page first.");
        }
        return choices.columns().get().contains(boardColumn)
                ? Optional.empty()
                : Optional.of("Choose one of the board's columns.");
    }
}
