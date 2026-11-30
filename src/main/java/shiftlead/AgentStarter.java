package shiftlead;

import org.springframework.stereotype.Component;

import shiftlead.run.Run;
import shiftlead.run.RunRequest;
import shiftlead.run.RunRequest.Starter;
import shiftlead.run.RunRequest.Target;
import shiftlead.run.RunService;

/** Starts a run for an agent: its skill, with the agent's own model and instructions on top. */
@Component
class AgentStarter {

    private final ProjectStore projects;
    private final SkillStore skills;
    private final RunTargets targets;
    private final RunService runs;

    AgentStarter(ProjectStore projects, SkillStore skills, RunTargets targets, RunService runs) {
        this.projects = projects;
        this.skills = skills;
        this.targets = targets;
        this.runs = runs;
    }

    /**
     * A scheduled agent's job, on its repo and branch.
     *
     * @throws RunTargets.Rejected when the repo's default branch is needed and cannot be read
     */
    Run startJob(Agent agent, String trigger) {
        return start(agent, targets.onRepo(agent.repoId(), agent.branch() == null ? "" : agent.branch(),
                projects.repo(agent.repoId()).stream().toList()), trigger);
    }

    /**
     * A state agent's run on one issue of its project.
     *
     * @throws RunTargets.Rejected when what was typed is not an issue the project can run on
     */
    Run startOnIssue(Agent agent, String issue, String trigger) {
        return start(agent, targets.onIssue(issue, projects.reposOf(agent.projectId())), trigger);
    }

    private Run start(Agent agent, RunTargets.Where where, String trigger) {
        Skill skill = skills.skill(agent.skillId()).orElseThrow();
        Target target = where.target();
        return runs.start(new RunRequest(agent.projectId(), where.repo().id(), where.repo().ref(),
                where.repo().imageOrDefault(), agent.model() == null ? skill.model() : agent.model(), target,
                skill.name(), skill.description(), skill.instructions(), trigger,
                new Starter(agent.id(), agent.name(), agent.instructions())));
    }
}
