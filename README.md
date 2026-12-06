# Geschäftsführer

A local web UI and daemon for managing, scheduling and running Claude Code skills against GitHub repos. Inspired by [formann](https://github.com/jervell/formann), but driven from a web UI with schedules and GitHub-triggered runs instead of the console.

"Geschäftsführer" is German for managing director: the one who hands out the work and sees that it gets done. Where umlauts cannot go, it is spelled `geschaeftsfuehrer`.

- [`docs/brief.md`](docs/brief.md): what we are building, the design decisions, and the build order.
- [`CLAUDE.md`](CLAUDE.md): stack and conventions for Claude Code sessions in this repo.

Status: slices 1 to 8 are built: projects, repos, skills, runs, jobs, agents, the board watcher that makes column agents react by themselves, and agents that run the app with a phone and a database of their own (see [agents that run the app](#agents-that-run-the-app)). Agents work in any language a Docker image exists for: see [a base image per repo](#any-language-a-base-image-per-repo).

![The office: a Developer finishes an issue and walks it to the board, and the Reviewer sits down to review it](docs/img/office.gif)

Every project has an **office**: its agents as little figures who sleep when they are off, stand at the board when they watch a column, sit at a desk when they work, and walk an issue over to the board when they hand it on. It moves as things happen.

![A project's board, with the agent on each column and the issue one of them is working on](docs/img/board.png)

| | |
|---|---|
| ![The dashboard: what is running, waiting and done across every project](docs/img/dashboard.png) | ![One run: what it worked on, what it concluded, and its log](docs/img/run.png) |
| The dashboard, across every project | One run, from issue to pull request |

The screenshots show made-up data.

## Running

```bash
mvn -q -DskipTests package && java -jar target/geschaeftsfuehrer-0.1.0-SNAPSHOT.jar
```

Then open <http://127.0.0.1:8080>. The front page is the dashboard: what is running, what waits, and what needs you, across every project. State lives in `data/geschaeftsfuehrer.db`. Test with `mvn test`.

## Linux, and Windows through WSL2

Geschäftsführer is built and used on macOS. It should run on Linux, and on Windows inside WSL2 (Ubuntu
there is ordinary Linux), with three changes, but nobody has tried that yet:

- **Docker instead of Colima.** Install Docker (in WSL2: Docker Desktop's WSL integration, or Docker
  installed inside WSL) and start Geschäftsführer with an empty Colima command. Runs then use that Docker,
  without Colima's separate VM.
- **Tokens from the environment.** There is no macOS keychain, so switch it off and pass the tokens as
  variables, from a password manager or a file only you can read:

  ```bash
  export GESCHAEFTSFUEHRER_GITHUB_TOKEN=… GESCHAEFTSFUEHRER_CLAUDE_TOKEN=…
  java -jar target/geschaeftsfuehrer-0.1.0-SNAPSHOT.jar \
      --geschaeftsfuehrer.colima.command= \
      --geschaeftsfuehrer.github.keychain=false --geschaeftsfuehrer.claude.keychain=false
  ```

- **No GitHub App and no phones.** A GitHub App's private key is kept in the macOS keychain, so projects
  act as you, with your token. Phones need a kernel module only Geschäftsführer's own Colima VM can load;
  runs with the app's environment still get their database.

Native Windows, outside WSL2, is not supported.

## GitHub token

Geschäftsführer reads a personal access token from the macOS keychain. Store it once; the command prompts for the token, so it never lands in your shell history:

```bash
security add-generic-password -U -s geschaeftsfuehrer-github -a "$USER" -w
```

A fine-grained token with read access to metadata and issues on the repos you add is enough for now. `GESCHAEFTSFUEHRER_GITHUB_TOKEN` in the environment overrides the keychain.

To run skills, the token also needs write access to issues, contents and pull requests on those repos.

## GitHub App (optional)

To have Geschäftsführer act as a bot and not as you, give an organisation its own private GitHub App. On a project's Settings tab, under "GitHub identity", press "Create a GitHub App for …". GitHub shows the app filled in; press "Create GitHub App", then install it on the repos Geschäftsführer should work on. Back on the Settings tab, switch "Act as" to the organisation's GitHub App.

You need to be an owner of the organisation. The app's private key is stored in the macOS keychain. Projects you do not switch keep using your personal token.

## Claude token

Agents think with your Claude subscription. Create a long-lived token and store it; the second command prompts for it:

```bash
claude setup-token
```

```bash
security add-generic-password -U -s geschaeftsfuehrer-claude -a "$USER" -w
```

`GESCHAEFTSFUEHRER_CLAUDE_TOKEN` in the environment overrides the keychain. Every run draws on the same usage window as your own Claude Code sessions.

## Running a skill

Runs need [Colima](https://github.com/abiosoft/colima) and the Docker command line (`brew install colima docker`). Geschäftsführer starts its own Colima VM, called `geschaeftsfuehrer`, the first time a run needs it: 24 GB of memory, and only the `data` folder of your Mac mounted into it. Your own Docker setup is left alone. Not on a Mac, or would rather not use Colima? Set `geschaeftsfuehrer.colima.command=` (empty): runs then use whatever Docker the machine has, without the VM's isolation and without phones. The first run builds the `geschaeftsfuehrer-agent` image, which takes a few minutes.


- **On an issue:** on a project's Runs tab, paste an issue URL, choose a skill and press "Run now". The run works on the issue's own branch, `geschaeftsfuehrer/issue-<n>`, comments its result on the issue, and opens or updates a pull request if it committed anything. A later run on the same issue continues that branch.
- **As a job:** leave the issue empty and pick a repo, and optionally a branch. A job has no issue; whatever it finds it raises as new issues, labelled `geschaeftsfuehrer`.

Each run keeps its files under `data/runs/<id>/`: the prompt the agent was given, the skill, the clone it worked in, the issue drafts it left, a readable `log.txt` and the raw `events.jsonl`.

## Picking an issue up yourself

Some work needs your own machine: a database, a login the sandbox never gets. Every comment an agent
posts ends with a **Continue locally** link, and a run's page has a **Continue in Claude** button. Both
open Claude's desktop app in your own checkout of the repo, with a prompt typed in that points it at the
issue and the agents' branch. Say where your checkout is under **My folder** in the project's Settings;
without it Claude asks.

## Agents that run the app

An agent can be given the app's environment: tick **Give its runs the app's environment** on the agent, or
the box on the run form. Each run then gets, on a network of its own:

- **A phone**, when the repo has an Android app: Android 14 in a container, the size of a typical phone
  today (1080 × 2400 at 420 dpi), which the agent drives with adb. The agent can't become root on it, and
  only that run's agent can reach it. Phones need Geschäftsführer's own Colima VM.
- **A database**, when the repo's default branch has a Supabase config: a Supabase stack started from the
  repo, with the branch's migrations, seed and functions, and the default branch's `config.toml`.

Both are thrown away when the run ends. How to build the app against them is the repo's own business, in
its `CLAUDE.md`. Screenshots the agent saves are pushed to a `geschaeftsfuehrer/screenshots` branch of the
repo and shown in its comment on the issue.

While a run has a phone you can watch it: the run's page shows the phone's screen live, as the agent taps
through the app. In the office, an agent whose run has a phone has it lit on its desk, and a run with a
database has a small drum beside the desk.

Give the repo a development seed (`supabase/seed.sql`) with a
test login and something to look at, or the agent starts from an empty database.

## Any language: a base image per repo

Runs happen in a container. Out of the box it can build and test JavaScript, TypeScript and Python. For anything else, give the repo a **base image** on the project's Settings tab: an image that has what the repo needs to build and test.

| The repo is | A base image that works |
|---|---|
| Node, React, TypeScript | none needed: the default is `node:22-bookworm-slim` |
| Java with Maven | `maven:3-eclipse-temurin-21` |
| Java or Kotlin with Gradle | `gradle:jdk21` |
| Go | `golang:1` |
| .NET | `mcr.microsoft.com/dotnet/sdk:10.0` |
| Rust | `rust:1` |
| Python | `python:3` |
| Flutter | `ghcr.io/cirruslabs/flutter:stable` |
| Android | `ghcr.io/cirruslabs/android-sdk:36` |

Any other image works too, as long as it is Debian or Ubuntu based. Alpine images do not. Images with a large SDK inside, such as Flutter's, come out several gigabytes bigger than their base, because the SDK's folder has to be handed to the agent.

- **You only name the base.** Geschäftsführer adds the agent's own tools on top the first time a run needs the image: the Claude CLI, git, and `crapper`, `dryer` and `mutator`. That first run takes a few minutes; after that it is instant.
- **It suggests one.** When you add a repo, Geschäftsführer looks at its files and proposes a base image, such as the Maven one for a repo with a `pom.xml`. "Suggest" looks again; "Use it" takes the suggestion.
- **"Rebuild"** builds the image again on the base as it is now, for when a tag such as `maven:3` has moved on.
- **Name images you trust.** The image runs with your Claude login and the repo's code inside it.

## Agents

At most two agents work at once across every project, since they all draw on the same Claude usage. Change the number under **Settings** in the top bar; a project can have a lower cap of its own on its Settings tab. A run you start by hand always starts.

An agent is a skill put to work in a project. Open a project and follow "Agents".

- **On a schedule:** pick a skill, a repo and a cron expression such as `0 6 * * 1` (Mondays at 06:00, this Mac's time). The agent runs as a job and raises issues for what it finds. At most two runs go at once; the rest wait their turn. An agent that fails three times in a row switches itself off and says why.
- **On issues in a board column:** connect the project's GitHub Projects board on the project's Settings tab first. The agent runs when an issue is moved into its column, and again when someone who can push comments on an issue there, after two quiet minutes. Issues already in the column are left alone unless you press "Run on all". Choose "Don't wait" on an agent whose skill talks with you, such as `grill`: it then answers a comment within about a minute, and its board is checked every 10 seconds. Choose "Remember the conversation" to have each run on an issue carry on where the last one stopped; the run page says whether a run continued a conversation, and "Forget conversations" on the agent makes it start over. A comment that wakes an agent gets 👀 at once, and an agent that has nothing to add answers with a 👍 instead of a comment.
- **Handing over:** a column agent can have rules such as "if it ends with Status: done, move to In review". The next column's agent then picks the issue up. After six moves by agents with no person involved, the issue stops and waits for you.
- **Activity:** each project has an Activity page showing what Geschäftsführer noticed and what it did about it.

The token needs **Projects** under Organization permissions: Read-only to watch a board, Read and write to move cards.

Every agent has a "Run now" button that uses its own settings.
