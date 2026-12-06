package geschaeftsfuehrer.agent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import geschaeftsfuehrer.project.RunTargets;
import geschaeftsfuehrer.run.ModelName;

/**
 * An agent as a person typed it. Check {@link #problems} before trusting it. Empty strings mean "none".
 *
 * @param workingColumn on a column: where it takes an issue as it starts on it; empty for nowhere
 * @param eager     on a column: do not wait for the issue to go quiet
 * @param remembers on a column: continue the conversation on each issue
 * @param appEnvironment its runs get a phone and a database of their own, when the repo has an app
 */
public record AgentForm(String name, Long skillId, String instructions, String model, String kind, Long repoId,
        String branch, String cron, String boardColumn, String workingColumn, boolean eager, boolean remembers,
        boolean appEnvironment, List<Rule> rules) {

    public static final AgentForm EMPTY = new AgentForm("", null, "", "", Agent.SCHEDULE, null, "", "", "");

    /** "If the run ends with this status, move the issue to that column." */
    public record Rule(String status, String column) {

        static final Rule NONE = new Rule("", "");
    }

    /** How many rules the form has room for. */
    public static final int RULE_ROWS = 4;
    private static final int MAX_STATUS = 60;

    private static final int MAX_NAME = 100;
    private static final int MAX_INSTRUCTIONS = 10_000;

    /**
     * What an agent may refer to in its project.
     *
     * @param columns the board's columns, or empty when the project has no board to read them from
     */
    public record Choices(Set<Long> skills, Set<Long> repos, Optional<List<String>> columns, Set<String> takenColumns) {

        Choices(Set<Long> skills, Set<Long> repos, Optional<List<String>> columns) {
            this(skills, repos, columns, Set.of());
        }
    }

    public AgentForm {
        name = name.strip();
        instructions = instructions.replace("\r\n", "\n").strip();
        model = model.strip();
        kind = kind.strip();
        branch = branch.strip();
        cron = cron.strip();
        boardColumn = boardColumn.strip();
        workingColumn = workingColumn.strip();
        rules = rules.stream()
                .map(rule -> new Rule(rule.status().strip(), rule.column().strip()))
                .filter(rule -> !rule.status().isEmpty() || !rule.column().isEmpty())
                .toList();
    }

    public AgentForm(String name, Long skillId, String instructions, String model, String kind, Long repoId,
            String branch, String cron, String boardColumn) {
        this(name, skillId, instructions, model, kind, repoId, branch, cron, boardColumn, "", false, false, false, List.of());
    }

    public AgentForm withRules(Map<String, String> statusToColumn) {
        return new AgentForm(name, skillId, instructions, model, kind, repoId, branch, cron, boardColumn, workingColumn, eager,
                remembers, appEnvironment,
                statusToColumn.entrySet().stream().map(rule -> new Rule(rule.getKey(), rule.getValue())).toList());
    }

    /** The rule in a row of the form, or an empty one. */
    public Rule rule(int row) {
        return row < rules.size() ? rules.get(row) : Rule.NONE;
    }

    /** The rules to store: the status, lower-cased so it is matched whatever its case, to its column. */
    public Map<String, String> rulesByStatus() {
        Map<String, String> byStatus = new LinkedHashMap<>();
        rules.forEach(rule -> byStatus.put(rule.status().toLowerCase(), rule.column()));
        return byStatus;
    }

    public boolean scheduled() {
        return Agent.SCHEDULE.equals(kind);
    }

    /** What is wrong, by field. Empty when the agent can be saved. */
    public Map<String, String> problems(Choices choices) {
        Map<String, String> problems = commonProblems(choices);
        if (scheduled()) {
            scheduleProblems(choices, problems);
        } else if (Agent.STATE.equals(kind)) {
            columnProblem(choices).ifPresent(problem -> problems.put("boardColumn", problem));
            workingProblem(choices).ifPresent(problem -> problems.put("workingColumn", problem));
            rulesProblem(choices).ifPresent(problem -> problems.put("rules", problem));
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
        if (!branch.isEmpty() && !RunTargets.isBranchName(branch)) {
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
        if (!choices.columns().get().contains(boardColumn)) {
            return Optional.of("Choose one of the board's columns.");
        }
        return choices.takenColumns().contains(boardColumn)
                ? Optional.of("Another agent already works on that column. A column has one agent.")
                : Optional.empty();
    }

    /** What is wrong with the column to work in; it is optional, but a column still has one agent. */
    private Optional<String> workingProblem(Choices choices) {
        if (workingColumn.isEmpty()) {
            return Optional.empty();
        }
        if (workingColumn.equals(boardColumn) || !choices.columns().orElse(List.of()).contains(workingColumn)) {
            return Optional.of("Choose another column of the board to work in, or none.");
        }
        return choices.takenColumns().contains(workingColumn)
                ? Optional.of("Another agent already works in that column. A column has one agent.")
                : Optional.empty();
    }

    /** What is wrong with the rules for moving an issue on; only an agent on a column has any. */
    private Optional<String> rulesProblem(Choices choices) {
        List<String> columns = choices.columns().orElse(List.of());
        if (rules.stream().anyMatch(rule -> rule.status().isEmpty() || rule.status().length() > MAX_STATUS)) {
            return Optional.of("Each rule needs a status of at most " + MAX_STATUS + " characters.");
        }
        if (rules.stream().anyMatch(rule -> !columns.contains(rule.column()))) {
            return Optional.of("Each rule needs one of the board's columns to move the issue to.");
        }
        return rulesByStatus().size() < rules.size()
                ? Optional.of("A status can only have one rule.")
                : Optional.empty();
    }
}
