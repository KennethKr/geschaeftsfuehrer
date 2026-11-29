# Shiftlead

A local web UI and daemon for managing, scheduling and running Claude Code skills against GitHub repos. Inspired by [formann](https://github.com/jervell/formann), but driven from a web UI with schedules and GitHub-triggered runs instead of the console.

"Shiftlead" is the English form of the Norwegian "skiftleder" (shift leader).

- [`docs/brief.md`](docs/brief.md): what we are building, the design decisions, and the build order.
- [`CLAUDE.md`](CLAUDE.md): stack and conventions for Claude Code sessions in this repo.

Status: slice 1 (skeleton) is built. Next is slice 2 in the brief.

## Running

```bash
mvn spring-boot:run
```

Then open <http://127.0.0.1:8080>. State lives in `data/shiftlead.db`. Test with `mvn test`.
