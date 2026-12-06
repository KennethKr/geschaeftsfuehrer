# Geschäftsführer: project brief

Written 29 November 2026, from the design conversation that started this project.

## What it is

A tool that runs on your own machine and lets you manage Claude Code skills from a web UI: see what is running, see what ran lately, define skills, and decide when they run. Runs are triggered by a schedule or by activity on GitHub (a new issue, a new comment, a changed state).

It is inspired by [formann](https://github.com/jervell/formann). Formann is console-based, has a single runner that drains a queue of approved issues, and has no scheduler of its own. Geschäftsführer keeps formann's sandboxing ideas and changes the model: skills are first-class, each with its own triggers, managed from a UI.

## Decisions made

| Area | Decision |
|---|---|
| Where it runs | Locally, as one daemon that also serves the UI on `127.0.0.1`. No hosted services. |
| Backend | Spring Boot (Java), single jar. |
| Storage | SQLite file for state; run logs as files on disk. |
| UI | Thymeleaf with htmx, server-sent events for live status and logs. Decided 29 November 2026 over React with Tailwind: one jar, no second build. |
| GitHub signals | Polling, not webhooks. Works without a public endpoint and catches up after downtime. |
| GitHub identity | A GitHub App (bot identity, per-repo permissions, short-lived tokens). Start with a personal token behind the same interface. |
| GitHub App | A private GitHub App owned by an organisation gives Geschäftsführer a bot identity there. It is created from Geschäftsführer in one go with GitHub's manifest flow: the browser goes to GitHub with the app's definition filled in, comes back with a code that is exchanged for the app and its private key, goes on to install it, and comes back again. The app asks only for what Geschäftsführer uses, has no webhooks, and is private to its organisation; a second organisation gets its own. Its key is kept in the keychain. Tokens last an hour, are made from the key when needed, and are reused until five minutes before they lapse. |
| Identity per project | Each project chooses who it acts as: the person, with their token, or its organisation's app. Switching to the app is only accepted when the app is installed and can see every repo of the project. Every run records who it acted as. Commits carry that identity's name. The bot's own comments are recognised by its account; with the personal token, by the hidden marker. A bot cannot approve a pull request it opened, so formal approvals still need a person or a second app. |
| GitHub token | Read from `GESCHAEFTSFUEHRER_GITHUB_TOKEN`, else the macOS keychain (service `geschaeftsfuehrer-github`), on every call. The app starts without one. The `installation` table waits for the GitHub App. |
| Browser exposure | Loopback binding does not stop other web pages in the browser. One filter refuses foreign `Host` headers (DNS rebinding) and foreign `Origin`s on state-changing requests (cross-site posts). |
| Scope | Multiple repos from the start. Top-level concept is a "project" that points at one or more repos and optionally a Projects board. |
| Agent execution | One Docker container per run, Claude CLI in headless mode, as formann does. |
| GitHub and the agent | The container holds no GitHub credentials. The daemon reads the issue and its comments into the prompt, and after a successful run pushes the agent's commits as a new branch, opens a pull request that references the issue, and posts the agent's closing message as a comment. A run that fails, is stopped or times out sends nothing. |
| Claude credential | A long-lived subscription token from `claude setup-token`, read from `GESCHAEFTSFUEHRER_CLAUDE_TOKEN` or the keychain (service `geschaeftsfuehrer-claude`) when a run starts, and passed to the container through the environment. |
| Skills | Owned by Geschäftsführer, not by a repo or the host. Each is one `SKILL.md` stored in SQLite and mounted read-only into the run's container, where the prompt invokes it as a slash command. |
| Container image | Each repo names a base image that has what it needs to build and test, such as `maven:3-eclipse-temurin-21`; none means `node:22-bookworm-slim` (decided 1 December 2026, replacing "a repo brings a finished image" and a plan for ready-made flavours per language: any language works, and there are no recipes to keep current). Geschäftsführer builds its own layer on top from a bundled Dockerfile the first time: the Claude CLI with a Node of its own, git, crapper, dryer and mutator, and the agent as user 1000. The base must be Debian or Ubuntu based, since the layer installs with apt. The image runs with the Claude login and the repo's code inside it, so it must be one the user trusts. |
| Issue is the unit of work | Skills chain through issue states (triage, develop, review, QA), not through pull requests. An issue has one work branch, `geschaeftsfuehrer/issue-<n>`: each run continues it, later commits update the same pull request, and every run's comment lands on the issue so the next run reads it. A review is a comment starting `Status: approve` or `Status: request changes`; a formal GitHub approval needs the bot identity. |
| Jobs | A run can also be a job: no issue, just a repo on a branch. What a job has to say it raises as new issues, one per finding or idea, which land in the backlog. The agent writes one markdown file per issue into a folder; the daemon files them, labelled `geschaeftsfuehrer` and `geschaeftsfuehrer:<skill>`, if the run succeeds. The prompt lists what that skill raised before so nothing is raised twice. Any run may raise issues this way. |
| Agents | A skill is a tool on the shelf. An agent is a skill put to work in a project: a name, a skill, optional extra instructions and model on top of the skill's, and when it works. Either on a schedule, as a job on one repo and branch, or on the issues in a board column. A column has one agent and an agent has one column. |
| What wakes a column agent | An issue being moved into its column, or a comment there from someone who can push to the repo. Not edits to the issue, not strangers, and never Geschäftsführer's own comments, which are recognised by their hidden marker because they are posted with the owner's token. The agent starts once the issue has been quiet for two minutes, so several things in a row become one run; something arriving during a run leads to exactly one more. Issues already in the column when an agent starts watching are left alone; a button runs it on all of them. |
| Watching the board | The board has no "changed since", so once a minute it is fetched and compared with the last snapshot; comments are read per repo from where the last look got to. Only projects with a board and a switched-on column agent are watched. Everything noticed is recorded once, by where it came from, with what was done about it: the Activity page. Moves and comments missed while Geschäftsführer was off are acted on if no older than seven days. |
| Agents that do not wait | A column agent can be told not to wait for quiet (decided 30 November 2026, for skills that talk with a person a question at a time, such as `grill`). It starts on the look that sees the move or comment; a second comment straight after costs one more run. Boards with such an agent are looked at every 10 seconds, the rest every minute, because every look costs GitHub requests out of 5,000 an hour. The comments question is asked with the last answer's tag, so "nothing new" costs nothing; the board query cannot do that. The choice is the agent's, not the skill's. |
| Agents that remember | A column agent can be told to remember its conversation on each issue (decided 30 November 2026). Its next run on the issue continues the same Claude session, kept as files under `data/sessions/`, and is told only what is new: comments since its last run, and the issue itself if it was rewritten. One conversation per agent and issue, so a reviewer still comes in cold. It ends when the issue leaves the agent's column, after 14 days unused, when the agent's skill, instructions or column change (a model change alone does not count), or by hand. A conversation that cannot be continued is started afresh in the same run, and the run says so; a continued run that fails after doing work is an ordinary failure. Jobs and runs started by hand without an agent never remember. |
| Reactions | Two uses (decided 30 November 2026). Geschäftsführer puts 👀 on a comment the moment it wakes an agent, so its author sees on GitHub that an answer is coming. And an agent may answer with a reaction: a line `React: +1` as the first or second line of its closing message puts that reaction on the latest comment that is not Geschäftsführer's own, or on the issue when there is none. If nothing but a `Status:` line is left, no comment is posted. Every run on an issue is told it may do this. A reaction GitHub refuses is noted in the run's log and fails nothing. |
| Kept copy of each repo | The daemon keeps a bare copy of every repo under `data/repos/`, brings it up to date before a run, and clones from it, because cloning from GitHub took about 7 seconds a run against about 1. The agent's clone shares no files with the copy and names GitHub as its origin, so nothing an agent does reaches a later run. A broken copy is thrown away and fetched again. |
| The office | A project can be seen as a 2D office (decided 3 December 2026): each agent is a pixel-art figure in the room its state puts it in. Bedroom: switched off, or scheduled and not due. The board: watching its column; the wall board is the project's real board. Desks, one per run allowed at once: working, with the issue and the latest log line in a bubble. Coffee corner: woken but not started. Sick bay: gave up, or its board cannot be read. An agent that moves an issue on walks it to the board. It is a Board/Office toggle on the Overview with a full-screen page, and the dashboard shows every project as a floor of one building. The server decides who is where and pushes it over one connection, checked once a second for offices someone is watching; the page only draws. The figures are drawn by hand as grids in `static/office/sprites.js`, one figure recoloured per agent from its name, so a sprite pack can replace them later. This is the one place client-side script is more than a small widget; it still needs no build step. |
| Raised issues go on the board | An issue a run raises is added to the project's board, in its first column, where new work waits (decided 5 December 2026, after a job raised three issues that nobody saw because they were on no board). It arrives there like any new issue, so an agent on that column picks it up. An issue that cannot be put on the board is still raised; the run's log says why. A project without a board gets the issue and nothing more. |
| Continuing by hand | Some work needs the person's own machine: a database, credentials the sandbox never holds. Every comment an agent posts ends with a "Continue locally" link to this app on the person's machine, and an issue run's page has a "Continue in Claude" button (decided 5 December 2026). Both lead to a page whose button opens Claude's desktop app through `claude://code/new`, in the folder the person named for the repo, with a prompt typed in but not sent. GitHub shows only http links, which is why the comment links here and not to Claude. The prompt names the repo, the issue and the agents' branch, and takes nothing from the issue's title or text: what strangers wrote there must not become the person's own words. For anyone else reading the issue the link is dead, which is fine while the person is the only reader. |
| An app environment per run | An agent can be given the app's environment: a phone and a database of its own for each run, so it can work from database to screen and see the result (decided 6 December 2026, grilled the same day). Runs happen on Colima, not Docker Desktop: its Linux VM can load the kernel module Android needs. Geschäftsführer owns its own Colima profile, starts it, loads the module, and mounts only `data/` into it. The VM gets 24 GB; the existing caps on runs at once are the only limit. A tick box on the agent (and on the run form) asks for the environment; what it holds is read from the repo: a phone if the repo has an Android app, a Supabase if it has `supabase/config.toml`, or both. Each run gets its own network holding its agent, phone and Supabase, with the sandbox firewall; it is thrown away with the run, and so are the phone and the database. The phone is redroid (Android as a container). It has to run privileged, so the agent is kept from becoming root in it: a production-style build (`ro.debuggable=0`), `su` blocked, and adb that accepts only the run's own key. A Cuttlefish virtual phone was tried and booted too slowly inside Colima's VM to start one per run. The agent drives the phone with plain adb and screenshots. Supabase is started by the CLI with an empty environment and `config.toml` as it is on the default branch, because an agent can edit that file and it can read the environment and files; migrations, seed and functions come from the run's checkout. Each repo carries a development seed with a test login and data to look at. Geschäftsführer says where the phone and database are, in environment variables and a paragraph of the prompt; the repo's `CLAUDE.md` says how to build and run the app against them. Screenshots the agent takes are pushed to a `geschaeftsfuehrer/screenshots` branch of the repo it works on and embedded in its comment, so they are seen on GitHub. An environment that will not start fails the run before the agent starts, and does not count against the agent. |
| A column to work in | A column agent may name a second column it takes an issue to as it starts on it (decided 4 December 2026), so that an issue picked up from Ready shows as In progress while it is worked on. It is not a hand-over: it counts for nothing against the limit on moves and says nothing on the issue; the trail has it. Both columns are the agent's own, so a comment or a card arriving in either wakes it, its memory of the issue survives the move, and no other agent may use either. A move GitHub refuses is noted and the run goes on. |
| Moving issues on | An agent may move an issue when its run succeeds, by rules a person writes on the agent: "if it ends with this status, move to that column". The agent only reports its conclusion, as the `Status:` line its message starts with; a status without a rule leaves the issue where it is, so a human gate is a missing rule. The next column's agent starts without the quiet wait. After six moves by agents with no person involved, the next is refused, Geschäftsführer says so on the issue, and it waits; anything a person does resets the count. Needs the token's Projects write permission. |
| States | A state is a column of the project's GitHub Projects board, not a label. A project points at one board; it is read when connected, so a wrong address or missing permission shows at once, and the agent form offers its real columns. Boards are read through GraphQL and need the token's Projects permission. Fine-grained tokens cannot reach boards owned by a personal account. |
| Schedules | A five-field cron expression in the Mac's local time, or a shortcut such as `@daily`. The form shows when it next comes round. A moment missed while Geschäftsführer was not running is made up for once, a couple of minutes after start-up, if it is no older than 24 hours. |
| Limits on agents | At most two runs at once, across every project, because every run draws on the same Claude usage; the number is set on the Settings page (since 3 December 2026) and counts from the next time an agent is due. A project may have a lower cap of its own, set on its Settings tab, so one busy project cannot take every slot; an agent held back by its project's cap keeps its place in line while agents of other projects start. Scheduled agents that are due wait their turn, and an agent still busy with its last run skips its turn. "Run now" by hand ignores the cap. An agent that fails or times out three times in a row switches itself off and says why; a success wipes the slate, and being stopped by hand does not count. |
| Image naming and suggestions | An image is tagged with a hash of the bundled Dockerfile and the base's name, so a change to either is built on the next run; "Rebuild" removes it so the next run fetches the base afresh. When a repo is added, its file list is read once and a base image suggested from the build file nearest the top (`pom.xml`, `go.mod`, `pubspec.yaml` and so on); it is only a suggestion, and a Node project gets none. |
| Run limits | A Stop button, a 60-minute limit, and a 15-minute limit on silence. One active run per issue, enforced by a unique index. Runs left running by a restart are marked interrupted. |
| Baseline prompt | Every skill inherits a shared preamble: read the issue and its full comment history, then decide the next step. A skill adds only its own job. |

## Concepts

- **Project**: a named unit of work. Points at one or more repos and optionally a GitHub Projects board, and holds project-level settings (which column means "TODO", default model, concurrency limit).
- **Skill**: a prompt plus defaults, defined once in a library.
- **Agent** (earlier "skill binding"): a skill put to work in a project, with its own name, extra instructions and trigger.
- **Trigger**: either a schedule (cron expression) or an event (type plus filters such as repo, label, board column, author).
- **Event**: something that happened on GitHub, produced by the poller: `issue.created`, `comment.added`, `status.changed`, and so on.
- **Run**: one execution of a skill in one container, either on an issue or as a job on a branch.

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
- After a run the clone is the agent's, so the host never runs git inside it: its config and hooks could run anything. Commits are fetched out of it into a bare repo the daemon created, and pushed from there to a URL the daemon chose.
- Headless runs end when the agent stops talking. Scheduling tools and background shells are switched off, or the agent would wait for a resume that never comes.
- The outcome comes from the final `result` event's `is_error`, never from its wording or subtype: a failed run can still call itself "success". Lines of the event stream that do not parse are skipped.
- The Claude OAuth token is read from the OS keychain and passed as an environment variable through a pipe, not on the command line or in a file.
- The sandbox network blocks private address ranges. The VM forgets the rules on restart, so the daemon re-applies them before every run and does not start the agent if that fails.
- When minting a GitHub App token for a run, restrict it to the repo that run works on.
- One container image per repo, since toolchains differ.

## UI

| Level | Shows |
|---|---|
| Dashboard (the front page) | Across every project: what is running now, what waits to start, what needs you (agents that gave up, boards that cannot be read), and the latest runs |
| Projects | The list of projects; add one from a repo URL |
| One project, in tabs | Overview: the board's columns with the agent on each and the issues in them. Agents: each with its state, last run and actions. Runs: start one by hand, and the history. Activity: the trail. Settings: repos, board, GitHub identity, rename, delete |
| One run | Trigger, issue (as a link to GitHub), live status, log, outcome |
| Skill library | All skills; create and edit |

One stylesheet (`static/app.css`) holds the look as tokens, with a light and a dark value each. Redesigned 30 November 2026; before that every page was a bare form.

## Build order

Each slice leaves the app runnable.

1. **Skeleton**: Spring Boot app with SQLite and Flyway, serving one page on `127.0.0.1`.
2. **Projects and GitHub read access**: create a project by pasting a repo (it is named after the repo and can be renamed), add and remove further repos, authenticate with a personal token behind the GitHub interface, and show each repo's live status. No issue list: GitHub is where issues are worked on, so Geschäftsführer only links to them from events and runs.
3. **Skill library**: create, edit and delete skills (a name and a prompt), and enable them per project. No triggers yet.
4. **Manual run**: paste an issue URL and choose a skill; the run happens in a container, streams its log to the page, and ends in a comment and, if there are commits, a pull request. Done before the poller because it carries the most risk (Docker, the Claude CLI, its event stream) and is the first point where the app does useful work. Starting a run is one operation that triggers will call too.
5. **Work branch per issue, and jobs**: runs continue an issue's branch; a run without an issue is a job that raises issues.
6. **Agents**: per-project setup of both kinds, a clock that starts scheduled agents, and the board connection.
7. **Board watcher and live column agents**: the snapshot, comments, the quiet wait, catch-up, the Activity trail, and moving issues on by rule.

8. **An app environment per run**, in this order:
   1. Colima, owned by Geschäftsführer: its own profile with 24 GB, mounting only `data/`, loading Android's kernel module on start. Runs work as before, on Colima.
   2. One network per run, with the firewall, still without a phone or a database.
   3. The tick box and the phone: a locked-down redroid per run, a per-run adb key, the environment variables and the prompt's paragraph.
   4. Supabase per run: first a short spike (two stacks side by side on networks we choose, started from the default branch's config with an empty environment), then the build. Frempå needs its development seed then.
   5. Screenshots on the `geschaeftsfuehrer/screenshots` branch, embedded in the comment.

Later: a second app for formal reviews, webhooks as a second event source, notifying a person.

## Open questions

- **Board ownership**: GitHub Apps appear to work with organization-owned Projects boards but not boards on a personal account. Check GitHub's current docs; if true, either move the board to an organization or use a user token for board queries only.
- **Notifying a person**: an agent that switches itself off, or an issue stopped by the limit on moves, is only visible in Geschäftsführer and as a comment. Decide what should reach out, and how.
