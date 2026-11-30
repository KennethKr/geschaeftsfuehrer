# Shiftlead

A local web UI and daemon for managing, scheduling and running Claude Code skills against GitHub repos. Inspired by [formann](https://github.com/jervell/formann), but driven from a web UI with schedules and GitHub-triggered runs instead of the console.

"Shiftlead" is the English form of the Norwegian "skiftleder" (shift leader).

- [`docs/brief.md`](docs/brief.md): what we are building, the design decisions, and the build order.
- [`CLAUDE.md`](CLAUDE.md): stack and conventions for Claude Code sessions in this repo.

Status: slices 1 to 6 are built (projects, repos, skill library, runs, jobs, agents). Next is slice 7, the poller, in the brief.

## Running

```bash
mvn -q -DskipTests package && java -jar target/shiftlead-0.1.0-SNAPSHOT.jar
```

Then open <http://127.0.0.1:8080>. State lives in `data/shiftlead.db`. Test with `mvn test`.

## GitHub token

Shiftlead reads a personal access token from the macOS keychain. Store it once; the command prompts for the token, so it never lands in your shell history:

```bash
security add-generic-password -U -s shiftlead-github -a "$USER" -w
```

A fine-grained token with read access to metadata and issues on the repos you add is enough for now. `SHIFTLEAD_GITHUB_TOKEN` in the environment overrides the keychain.

To run skills, the token also needs write access to issues, contents and pull requests on those repos.

## Claude token

Agents think with your Claude subscription. Create a long-lived token and store it; the second command prompts for it:

```bash
claude setup-token
```

```bash
security add-generic-password -U -s shiftlead-claude -a "$USER" -w
```

`SHIFTLEAD_CLAUDE_TOKEN` in the environment overrides the keychain. Every run draws on the same usage window as your own Claude Code sessions.

## Running a skill

Runs need Docker. The first run builds the `shiftlead-agent` image, which takes a few minutes.

- **On an issue:** on a project page, paste an issue URL, choose a skill and press "Run now". The run works on the issue's own branch, `shiftlead/issue-<n>`, comments its result on the issue, and opens or updates a pull request if it committed anything. A later run on the same issue continues that branch.
- **As a job:** leave the issue empty and pick a repo, and optionally a branch. A job has no issue; whatever it finds it raises as new issues, labelled `shiftlead`.

Each run keeps its files under `data/runs/<id>/`: the prompt the agent was given, the skill, the clone it worked in, the issue drafts it left, a readable `log.txt` and the raw `events.jsonl`.

## Agents

An agent is a skill put to work in a project. Open a project and follow "Agents".

- **On a schedule:** pick a skill, a repo and a cron expression such as `0 6 * * 1` (Mondays at 06:00, this Mac's time). The agent runs as a job and raises issues for what it finds. At most two runs go at once; the rest wait their turn. An agent that fails three times in a row switches itself off and says why.
- **On issues in a board column:** connect the project's GitHub Projects board on the project page first; the token needs **Projects: Read-only** under Organization permissions. These agents are not active yet and can be run by hand on an issue.

Every agent has a "Run now" button that uses its own settings.
