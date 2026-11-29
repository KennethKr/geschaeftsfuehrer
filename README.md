# Shiftlead

A local web UI and daemon for managing, scheduling and running Claude Code skills against GitHub repos. Inspired by [formann](https://github.com/jervell/formann), but driven from a web UI with schedules and GitHub-triggered runs instead of the console.

"Shiftlead" is the English form of the Norwegian "skiftleder" (shift leader).

- [`docs/brief.md`](docs/brief.md): what we are building, the design decisions, and the build order.
- [`CLAUDE.md`](CLAUDE.md): stack and conventions for Claude Code sessions in this repo.

Status: slices 1 to 4 are built (projects, repos, skill library, manual runs). Next is slice 5, the poller, in the brief.

## Running

```bash
mvn spring-boot:run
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

Runs need Docker. On a project page, paste an issue URL, choose a skill and press "Run now". The first run builds the `shiftlead-agent` image, which takes a minute.

Each run keeps its files under `data/runs/<id>/`: the prompt the agent was given, the skill, the clone it worked in, a readable `log.txt` and the raw `events.jsonl`.
