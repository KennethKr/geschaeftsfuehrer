# Geschäftsführer

Local daemon with a web UI that schedules and runs Claude Code skills against GitHub repos. Read `docs/brief.md` before any design or implementation work: it holds the decisions already made and the build order.

## Stack

- Java 21+, Spring Boot, Maven. One runnable jar.
- SQLite in a single file under `data/`. Schema changes go through Flyway migrations, never by hand.
- UI: server-rendered Thymeleaf templates with htmx; Alpine.js only for small client-side widgets. No separate frontend build unless the brief changes. The one exception is the office (`static/office/`): a self-contained canvas script, still with no build step. It only draws; who is in which room is decided in `web/Office.java` and tested there.
- Live updates and run logs: server-sent events.
- Agents run as `docker run` containers with the Claude CLI in headless mode, in Geschäftsführer's own Colima VM, which mounts only `data/`. The daemon reads the CLI's JSON event stream.
- Run logs are files under `data/runs/`; the database stores only their paths.

## Layout

Code lives under `geschaeftsfuehrer`, one package per subject. A package may use the ones below it in this list, never the ones above, and no two packages use each other.

- `web`: every controller and page helper. Nothing depends on it.
- `agent`: agents, their clock and schedule, the board watcher, rules and hand-overs.
- `project`: projects, repos, and who a project acts as on GitHub.
- `skill`: the skill library.
- `run`: the run engine: sandbox, git, prompts, sessions.
- `github`: the GitHub client. REST calls in `RestGitHubClient`, board queries (GraphQL) in `BoardQueries`, the shared HTTP call in `GitHubHttp`.
- `github.model`: the records GitHub hands back.
- `secrets`: keychain, tokens, credentials, keys.

Tests that drive the whole app over HTTP sit in the top package; unit tests sit with what they test.

## Rules

- Bind the web server to `127.0.0.1` only. The UI can launch agents with repo access, so it must not be reachable from the network.
- Secrets (GitHub App private key, GitHub tokens, Claude OAuth token) come from the OS keychain or environment at runtime. Never write them to the repo, the database, logs, or a command line.
- Every event and run row carries a `repo_id`. Do not add code that assumes a single repo.
- GitHub access goes through one interface (`GitHubClient` or similar) so the personal-token implementation can be swapped for a GitHub App without touching callers.
- The poller turns API results into internal events. Skills subscribe to events; they never call the poller.
- Dedupe events by GitHub ID, not by timestamp.
- Ignore events authored by the agent's own identity, to prevent comment loops.
- At most one active run per issue.

## Working here

- Build in the slices listed in `docs/brief.md`, in order. Each slice should leave the app runnable.
- Test with `mvn test`. Poller and trigger logic need unit tests with recorded GitHub responses; do not call the live API from tests.
- Do not start Docker containers or the Colima VM, or write to GitHub, from tests.
- Reference implementation for sandboxing, token passing and event-stream parsing: formann's `framework/runner/run-the-queue.sh` and `framework/runner/README.md`.
