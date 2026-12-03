package geschaeftsfuehrer.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

import geschaeftsfuehrer.agent.Agent;
import geschaeftsfuehrer.agent.AgentStore;
import geschaeftsfuehrer.agent.BoardStore;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.Board;
import geschaeftsfuehrer.github.model.BoardRef;
import geschaeftsfuehrer.project.GitHubAppStore;
import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.Repo;
import geschaeftsfuehrer.run.RunStore;
import geschaeftsfuehrer.skill.SkillStore;

/** What each tab of a project shows, whichever controller ends up rendering it. */
@Component
public class ProjectPage {

    static final String OVERVIEW = "project";
    static final String RUNS = "project-runs";
    static final String SETTINGS = "project-settings";

    /** An account that owns repos of the project, and its GitHub App if it has one. */
    record Owner(String name, GitHubAppStore.App app) {}

    /** A column of the board: who works on it, and the issues in it. */
    record Column(String name, String agent, List<Card> cards) {}

    /**
     * An issue on the board.
     *
     * @param note what is happening to it right now, or empty
     */
    record Card(String label, String title, String url, String note) {}

    private final ProjectStore projects;
    private final SkillStore skills;
    private final RunStore runs;
    private final GitHubAppStore apps;
    private final GitHubIdentity identity;
    private final AgentRows agentRows;
    private final AgentStore agents;
    private final BoardStore board;
    private final geschaeftsfuehrer.run.RunLimits limits;

    ProjectPage(ProjectStore projects, SkillStore skills, RunStore runs, GitHubAppStore apps,
            GitHubIdentity identity, AgentRows agentRows, AgentStore agents, BoardStore board,
            geschaeftsfuehrer.run.RunLimits limits) {
        this.limits = limits;
        this.projects = projects;
        this.skills = skills;
        this.runs = runs;
        this.apps = apps;
        this.identity = identity;
        this.agentRows = agentRows;
        this.agents = agents;
        this.board = board;
    }

    /** The daily view: the board, the agents, and the latest runs. */
    String overview(Project project, Model model) {
        model.addAttribute("project", project);
        model.addAttribute("rows", agentRows.of(project.id()));
        model.addAttribute("badge", AgentRows.BADGE);
        model.addAttribute("runs", runs.runsOf(project.id()).stream().limit(5).toList());
        return OVERVIEW;
    }

    String runs(Project project, Model model) {
        model.addAttribute("project", project);
        model.addAttribute("repos", projects.reposOf(project.id()));
        model.addAttribute("skills", skills.skills());
        model.addAttribute("runs", runs.runsOf(project.id()));
        return RUNS;
    }

    /** What is set up once: the name, who the project acts as, its board and its repos. */
    String settings(Project project, Model model) {
        List<Repo> repos = projects.reposOf(project.id());
        model.addAttribute("project", project);
        model.addAttribute("repos", repos);
        model.addAttribute("defaultBase", geschaeftsfuehrer.run.DockerSandbox.DEFAULT_BASE);
        model.addAttribute("projectRuns", limits.inProject(project.id()).orElse(null));
        model.addAttribute("overallRuns", limits.atOnce());
        model.addAttribute("actsAs", identity.describe(project, repos));
        model.addAttribute("owners", repos.stream().map(Repo::owner).distinct()
                .map(owner -> new Owner(owner, apps.forOwner(owner).orElse(null))).toList());
        return SETTINGS;
    }

    /**
     * The board as it is on GitHub right now, with each column's agent and what is happening to
     * each issue. Read live, so it is right whether or not the board is being watched.
     */
    void board(Project project, Model model) {
        model.addAttribute("project", project);
        Optional<BoardRef> ref = Optional.ofNullable(project.boardUrl()).flatMap(BoardRef::parse);
        if (ref.isEmpty()) {
            model.addAttribute("noBoard", true);
            return;
        }
        switch (identity.clientFor(project).board(ref.get())) {
            case GitHubResult.Ok<Board> read -> model.addAttribute("columns", columns(project, read.value()));
            case GitHubResult.Failed<Board> failed ->
                    model.addAttribute("boardProblem", "Could not read the board. " + failed.failure().message());
        }
    }

    /** The board's columns with their cards, as read from GitHub now; empty when there is no board to read. */
    List<Column> wall(Project project) {
        return Optional.ofNullable(project.boardUrl()).flatMap(BoardRef::parse)
                .map(ref -> identity.clientFor(project).board(ref))
                .filter(read -> read instanceof GitHubResult.Ok<Board>)
                .map(read -> columns(project, ((GitHubResult.Ok<Board>) read).value()))
                .orElse(List.of());
    }

    private List<Column> columns(Project project, Board now) {
        Map<String, Long> repoIds = new java.util.HashMap<>();
        projects.reposOf(project.id()).forEach(repo -> repoIds.put(repo.fullName().toLowerCase(), repo.id()));
        List<BoardStore.Wake> wakes = board.wakes();
        List<Column> columns = new ArrayList<>();
        for (Board.Column column : now.columns()) {
            List<Card> cards = new ArrayList<>();
            for (Board.Item item : now.items()) {
                String repo = item.repo().owner() + "/" + item.repo().name();
                Long repoId = repoIds.get(repo.toLowerCase());
                if (column.name().equals(item.column()) && repoId != null) {
                    cards.add(new Card("#" + item.issueNumber(), item.title(),
                            "https://github.com/" + repo + "/issues/" + item.issueNumber(),
                            note(repoId, item.issueNumber(), wakes)));
                }
            }
            columns.add(new Column(column.name(),
                    agents.onColumn(project.id(), column.name()).map(Agent::name).orElse(null), cards));
        }
        return columns;
    }

    private String note(long repoId, int issueNumber, List<BoardStore.Wake> wakes) {
        if (runs.activeOn(repoId, issueNumber)) {
            return "running";
        }
        return wakes.stream().anyMatch(wake -> wake.repoId() == repoId && wake.issueNumber() == issueNumber)
                ? "starts soon"
                : "";
    }
}
