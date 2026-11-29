# Shiftlead: project brief

Written 29 November 2026, from the design conversation that started this project.

## What it is

A tool that runs on your own machine and lets you manage Claude Code skills from a web UI: see what is running, see what ran lately, define skills, and decide when they run. Runs are triggered by a schedule or by activity on GitHub (a new issue, a new comment, a changed state).

It is inspired by [formann](https://github.com/jervell/formann). Formann is console-based, has a single runner that drains a queue of approved issues, and has no scheduler of its own. Shiftlead keeps formann's sandboxing ideas and changes the model: skills are first-class, each with its own triggers, managed from a UI.

## Decisions made

| Area | Decision |
|---|---|
| Where it runs | Locally, as one daemon that also serves the UI on `127.0.0.1`. No hosted services. |
| Backend | Spring Boot (Java), single jar. |
| Storage | SQLite file for state; run logs as files on disk. |
| UI | Thymeleaf with htmx, server-sent events for live status and logs. Decided 29 November 2026 over React with Tailwind: one jar, no second build. |
| GitHub signals | Polling, not webhooks. Works without a public endpoint and catches up after downtime. |
| GitHub identity | A GitHub App (bot identity, per-repo permissions, short-lived tokens). Start with a personal token behind the same interface. |
| GitHub token | Read from `SHIFTLEAD_GITHUB_TOKEN`, else the macOS keychain (service `shiftlead-github`), on every call. The app starts without one. The `installation` table waits for the GitHub App. |
| Browser exposure | Loopback binding does not stop other web pages in the browser. One filter refuses foreign `Host` headers (DNS rebinding) and foreign `Origin`s on state-changing requests (cross-site posts). |
| Scope | Multiple repos from the start. Top-level concept is a "project" that points at one or more repos and optionally a Projects board. |
| Agent execution | One Docker container per run, Claude CLI in headless mode, as formann does. |
| Baseline prompt | Every skill inherits a shared preamble: read the issue and its full comment history, then decide the next step. A skill adds only its own job. |

## Concepts

- **Project**: a named unit of work. Points at one or more repos and optionally a GitHub Projects board, and holds project-level settings (which column means "TODO", default model, concurrency limit).
- **Skill**: a prompt plus defaults, defined once in a library.
- **Skill binding**: a skill enabled for a project, with that project's triggers and overrides.
- **Trigger**: either a schedule (cron expression) or an event (type plus filters such as repo, label, board column, author).
- **Event**: something that happened on GitHub, produced by the poller: `issue.created`, `comment.added`, `status.changed`, and so on.
- **Run**: one execution of a skill binding, usually for one issue, in one container.

## Data model

| Entity | Holds |
|---|---|
| Installation | GitHub account, installation ID |
| Project | name, board reference, settings |
| Repo | GitHub ID (its identity), owner and name (display only; they change on rename), installation, enabled, poll cursor, ETag, container image |
| Project repo | project, repo. A repo is one row however many projects point at it, so it is polled once. |
| Skill | name, prompt, default triggers |
| Skill binding | skill, project, triggers, overrides |
| Event | repo, type, issue, GitHub source ID (for dedupe), payload |
| Run | binding, event, status, start and end time, log path, outcome |

## How polling works

- **Issues**: list a repo's issues with `since=<last poll>`, `state=all`, sorted by `updated`.
- **Comments**: the repo-wide issue comments endpoint, also with `since`.
- **Idle polls**: send the previous `ETag` as `If-None-Match`; a `304` reply does not count against the rate limit.
- **Board status**: Projects boards are only reachable through GraphQL and have no "changed since" filter. Fetch the items with their Status and compare against the stored snapshot.
- **Dedupe**: poll with a small overlap and record processed issue and comment IDs. Timestamps alone lose or double-count events.
- **Cursor**: stored per repo, so the service catches up after being off.

## Trigger rules

- Ignore events authored by the agent's own identity. Until there is a bot identity, mark agent comments with a hidden marker and filter on it.
- Debounce per issue: several quick changes produce one run.
- One active run per issue, a limit per repo, and a global cap. The global cap matters most, because every run draws on the same Claude usage window.
- Only owners and collaborators can trigger runs. Text from anyone else is untrusted input to the agent.
- Keep a scheduled sweep alongside event triggers to catch anything missed.

## Sandbox, borrowed from formann

- The container mounts a separate clone of the repo, never the working copy.
- The agent commits locally; the daemon on the host moves the commits. No push credentials inside the container.
- The Claude OAuth token is read from the OS keychain and passed as an environment variable through a pipe, not on the command line or in a file.
- The sandbox network blocks private address ranges.
- When minting a GitHub App token for a run, restrict it to the repo that run works on.
- One container image per repo, since toolchains differ.

## UI

| Level | Shows |
|---|---|
| All projects | List with status, what is running now, recent failures |
| One project | Its repos, board, enabled skills with triggers, recent runs |
| One run | Trigger event, issue (as a link to GitHub), live status, log, outcome |
| Skill library | All skills; create and edit; enable per project |

## Build order

Each slice leaves the app runnable.

1. **Skeleton**: Spring Boot app with SQLite and Flyway, serving one page on `127.0.0.1`.
2. **Projects and GitHub read access**: create a project by pasting a repo (it is named after the repo and can be renamed), add and remove further repos, authenticate with a personal token behind the GitHub interface, and show each repo's live status. No issue list: GitHub is where issues are worked on, so Shiftlead only links to them from events and runs.
3. **Skill library**: create, edit and delete skills (a name and a prompt), and enable them per project. No triggers yet.
4. **Manual run**: a "run now" button that starts one skill on one issue in a container, streams the log to the page, records the outcome. Done before the poller because it carries the most risk (Docker, the Claude CLI, its event stream) and is the first point where the app does useful work.
5. **Poller and events**: poll with `since` and ETags, store deduplicated events, show an event feed.
6. **Triggers**: connect events and schedules to skill bindings, with debounce, one run per issue, and the self-comment filter.
7. **Triage skill and baseline prompt**: the first real skill, working on the TODO column of a board.

Later: GitHub App with an install flow, multiple installations, board polling for more than one project, webhooks as a second event source.

## Open questions

- **Board ownership**: GitHub Apps appear to work with organization-owned Projects boards but not boards on a personal account. Check GitHub's current docs; if true, either move the board to an organization or use a user token for board queries only.
- **Board change events**: confirm that moving a card does not update the issue's `updated_at`, which is why the board needs snapshot comparison.
