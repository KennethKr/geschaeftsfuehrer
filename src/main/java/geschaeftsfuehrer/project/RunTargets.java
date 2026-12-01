package geschaeftsfuehrer.project;

import java.util.List;
import java.util.Optional;

import geschaeftsfuehrer.github.GitHubClient;
import geschaeftsfuehrer.github.GitHubResult;
import geschaeftsfuehrer.github.model.GitHubRepo;
import geschaeftsfuehrer.github.model.Issue;
import geschaeftsfuehrer.github.model.IssueRef;
import geschaeftsfuehrer.run.ModelName;
import geschaeftsfuehrer.run.RunRequest.Target;

/**
 * Turns what a person typed when starting a run into where it runs and what it works on.
 * GitHub is asked through the client it is given: the one acting as the project has chosen.
 */
public final class RunTargets {

    private static final java.util.regex.Pattern BRANCH = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,200}");

    /** Whether git accepts this as a branch's name, and could never read it as an option. */
    public static boolean isBranchName(String name) {
        return BRANCH.matcher(name).matches() && !name.contains("..");
    }

    private RunTargets() {}

    /** What was typed cannot be run. The message is what the person is told. */
    public static final class Rejected extends RuntimeException {

        Rejected(String message) {
            super(message);
        }
    }

    /** The model typed for this run, or else {@code otherwise}; null leaves it to the CLI. */
    public static String modelFor(String typed, String otherwise) {
        String chosen = typed.strip();
        if (chosen.isEmpty()) {
            return otherwise;
        }
        if (!ModelName.valid(chosen)) {
            throw new Rejected(ModelName.PROBLEM);
        }
        return chosen;
    }

    /** Which repo a run is on, and what it works on there. */
    public record Where(Repo repo, Target target) {}

    public static Where onIssue(GitHubClient github, String typed, List<Repo> repos) {
        IssueRef ref = need(IssueRef.parse(typed),
                "Enter an issue as its GitHub URL, as owner/name#12, or as a number.");
        Repo repo = repoOf(ref, repos);
        return new Where(repo, new Target.OnIssue(issue(github, repo, ref.number())));
    }

    /** A job: the chosen repo, on the branch given or its default branch. */
    public static Where onRepo(GitHubClient github, Long repoId, String typedBranch, List<Repo> repos) {
        Repo repo = repoId == null && repos.size() == 1
                ? repos.get(0)
                : need(repos.stream().filter(candidate -> Long.valueOf(candidate.id()).equals(repoId)).findFirst(),
                        "Paste an issue URL, or choose a repo to run on.");
        String branch = typedBranch.strip();
        if (branch.isEmpty()) {
            branch = switch (github.getRepo(repo.ref())) {
                case GitHubResult.Ok<GitHubRepo> found -> found.value().defaultBranch();
                case GitHubResult.Failed<GitHubRepo> failed ->
                        throw new Rejected("Could not read " + repo.fullName() + ". " + failed.failure().message());
            };
        } else if (!isBranchName(branch)) {
            throw new Rejected("That does not look like a branch name.");
        }
        return new Where(repo, new Target.OnBranch(branch));
    }

    /** The project's repo the issue belongs to. A bare number only works when there is no doubt which repo. */
    private static Repo repoOf(IssueRef ref, List<Repo> repos) {
        if (ref.repo().isPresent()) {
            String named = ref.repo().get().owner() + "/" + ref.repo().get().name();
            return need(repos.stream().filter(repo -> repo.fullName().equalsIgnoreCase(named)).findFirst(),
                    named + " is not one of this project's repos.");
        }
        if (repos.size() != 1) {
            throw new Rejected(repos.isEmpty()
                    ? "Add a repo to the project first."
                    : "This project has several repos, so paste the issue's URL.");
        }
        return repos.get(0);
    }

    private static Issue issue(GitHubClient github, Repo repo, int number) {
        Issue issue = switch (github.getIssue(repo.ref(), number)) {
            case GitHubResult.Ok<Issue> found -> found.value();
            case GitHubResult.Failed<Issue> failed ->
                    throw new Rejected("Could not read " + repo.fullName() + "#" + number + ". " + failed.failure().message());
        };
        if (issue.isPullRequest()) {
            throw new Rejected(repo.fullName() + "#" + number + " is a pull request, not an issue.");
        }
        return issue;
    }

    public static <T> T need(Optional<T> wanted, String otherwise) {
        return wanted.orElseThrow(() -> new Rejected(otherwise));
    }
}
