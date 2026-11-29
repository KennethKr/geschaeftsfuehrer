# Shiftlead

A local web UI and daemon for managing, scheduling and running Claude Code skills against GitHub repos. Inspired by [formann](https://github.com/jervell/formann), but driven from a web UI with schedules and GitHub-triggered runs instead of the console.

"Shiftlead" is the English form of the Norwegian "skiftleder" (shift leader).

- [`docs/brief.md`](docs/brief.md): what we are building, the design decisions, and the build order.
- [`CLAUDE.md`](CLAUDE.md): stack and conventions for Claude Code sessions in this repo.

Status: slices 1 to 3 are built (projects, repos, GitHub read access, skill library). Next is slice 4, the manual run, in the brief.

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
