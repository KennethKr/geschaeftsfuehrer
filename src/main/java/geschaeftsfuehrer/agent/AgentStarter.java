package geschaeftsfuehrer.agent;

import org.springframework.stereotype.Component;

import geschaeftsfuehrer.project.GitHubIdentity;
import geschaeftsfuehrer.project.Project;
import geschaeftsfuehrer.project.ProjectStore;
import geschaeftsfuehrer.project.RunTargets;
import geschaeftsfuehrer.run.Run;
import geschaeftsfuehrer.run.RunRequest;
import geschaeftsfuehrer.run.RunRequest.Starter;
import geschaeftsfuehrer.run.RunRequest.Target;
import geschaeftsfuehrer.run.RunService;
import geschaeftsfuehrer.skill.Skill;
import geschaeftsfuehrer.skill.SkillStore;

/** Starts a run for an agent: its skill, with the agent's own model and instructions on top. */
@Component
public class AgentStarter {

    private final ProjectStore projects;
    private final SkillStore skills;
    private final GitHubIdentity identity;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AgentStarter.class);

    private final RunService runs;
    private final AgentMoves moves;

    AgentStarter(ProjectStore projects, SkillStore skills, GitHubIdentity identity, RunService runs, AgentMoves moves) {
        this.moves = moves;
        this.projects = projects;
        this.skills = skills;
        this.identity = identity;
        this.runs = runs;
    }

    /**
     * A scheduled agent's job, on its repo and branch.
     *
     * @throws RunTargets.Rejected when the repo's default branch is needed and cannot be read
     */
    public Run startJob(Agent agent, String trigger) {
        Project project = projects.project(agent.projectId()).orElseThrow();
        return start(project, agent, RunTargets.onRepo(identity.clientFor(project), agent.repoId(),
                agent.branch() == null ? "" : agent.branch(), projects.repo(agent.repoId()).stream().toList()), trigger);
    }

    /**
     * A state agent's run on one issue of its project.
     *
     * @throws RunTargets.Rejected when what was typed is not an issue the project can run on
     */
    public Run startOnIssue(Agent agent, String issue, String trigger) {
        Project project = projects.project(agent.projectId()).orElseThrow();
        Run run = start(project, agent, RunTargets.onIssue(identity.clientFor(project), issue,
                projects.reposOf(agent.projectId())), trigger);
        try {
            moves.takeUp(agent, run);
        } catch (RuntimeException e) {
            LOG.error("Taking {} to {} for run {} failed unexpectedly", run.target(), agent.workingColumn(), run.id(), e);
        }
        return run;
    }

    private Run start(Project project, Agent agent, RunTargets.Where where, String trigger) {
        Skill skill = skills.skill(agent.skillId()).orElseThrow();
        Target target = where.target();
        return runs.start(new RunRequest(agent.projectId(), where.repo().id(), where.repo().ref(),
                where.repo().baseImage(), agent.model() == null ? skill.model() : agent.model(), target,
                skill.name(), skill.description(), skill.instructions(), trigger,
                new Starter(agent.id(), agent.name(), agent.instructions(), agent.remembers(), agent.appEnvironment()),
                identity.accessFor(project, where.repo().owner())));
    }
}
