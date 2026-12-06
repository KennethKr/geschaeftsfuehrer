package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import geschaeftsfuehrer.github.model.RepoRef;
import geschaeftsfuehrer.run.GitWorkspace.Checkout;
import geschaeftsfuehrer.run.GitWorkspace.GitFailed;

class GitWorkspaceTest {

    static final RepoRef HELLO = new RepoRef("octocat", "Hello-World");
    static final String BRANCH = "geschaeftsfuehrer/issue-42-run-7";
    static final geschaeftsfuehrer.secrets.TokenSource TOKEN = () -> Optional.of("test-token");

    @TempDir
    Path temp;

    Path remote;
    Path runDir;
    GitWorkspace git;
    String url;
    /** Where the daemon keeps its own copy of the repo between runs. */
    Path kept;

    @BeforeEach
    void remoteWithOneCommit() throws Exception {
        String url0 = TestGit.remote(temp.resolve("github"), "octocat", "Hello-World", "main");
        remote = temp.resolve("github/octocat/Hello-World.git");
        runDir = Files.createDirectories(temp.resolve("run"));
        url = url0;
        kept = temp.resolve("data/repos/octocat/Hello-World.git");
        git = new GitWorkspace(url, temp.resolve("data"));
    }

    @Test
    void checksOutTheBaseBranchOnANewBranchForTheRun() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);

        assertThat(checkout.repo()).isEqualTo(runDir.resolve("repo"));
        assertThat(Files.readString(checkout.repo().resolve("README.md"))).isEqualTo("# Hello-World\n");
        assertThat(TestGit.git(checkout.repo(), "branch", "--show-current")).isEqualTo(BRANCH);
        assertThat(checkout.base()).isEqualTo(TestGit.git(remote, "rev-parse", "main"));
        assertThat(checkout.baseBranch()).isEqualTo("main");
        assertThat(checkout.continued()).isFalse();
    }

    @Test
    void aLaterRunContinuesOnTheBranchAnEarlierRunPushed() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(first.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(first.repo(), "Fix the greeting");
        git.collect(first);
        git.push(TOKEN, HELLO, first);

        Checkout second = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));

        assertThat(second.continued()).isTrue();
        assertThat(second.baseBranch()).isEqualTo("main");
        assertThat(TestGit.git(second.repo(), "branch", "--show-current")).isEqualTo(BRANCH);
        assertThat(second.repo().resolve("fix.txt")).exists();
        assertThat(second.base()).isEqualTo(TestGit.git(remote, "rev-parse", BRANCH));
        // The default branch is there to compare against.
        assertThat(TestGit.git(second.repo(), "log", "--format=%s", "origin/main..HEAD")).isEqualTo("Fix the greeting");
    }

    @Test
    void aLaterRunsCommitsAreAddedToTheSameBranchAndOnlyTheNewOnesAreCounted() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(first.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(first.repo(), "Fix the greeting");
        git.collect(first);
        git.push(TOKEN, HELLO, first);
        Checkout second = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));
        Files.writeString(second.repo().resolve("fix.txt"), "fixed properly\n");
        TestGit.commit(second.repo(), "Address the review");

        assertThat(git.collect(second)).isEqualTo(1);
        git.push(TOKEN, HELLO, second);

        assertThat(TestGit.git(remote, "log", "--format=%s", BRANCH))
                .isEqualTo("Address the review\nFix the greeting\nInitial commit");
    }

    @Test
    void aReviewThatCommitsNothingLeavesTheBranchAlone() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(first.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(first.repo(), "Fix the greeting");
        git.collect(first);
        git.push(TOKEN, HELLO, first);

        Checkout review = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("review")));

        assertThat(git.collect(review)).isZero();
    }

    @Test
    void aRunWithoutCommitsCollectsNothing() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);
        Files.writeString(checkout.repo().resolve("scratch.txt"), "left uncommitted");

        assertThat(git.collect(checkout)).isZero();
    }

    @Test
    void theAgentsCommitsArePushedAsANewBranch() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);
        Files.writeString(checkout.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(checkout.repo(), "Fix the greeting");
        Files.writeString(checkout.repo().resolve("test.txt"), "tested\n");
        TestGit.commit(checkout.repo(), "Add a test");

        assertThat(git.collect(checkout)).isEqualTo(2);
        git.push(TOKEN, HELLO, checkout);

        assertThat(TestGit.git(remote, "log", "--format=%s", BRANCH)).isEqualTo("Add a test\nFix the greeting\nInitial commit");
        assertThat(TestGit.git(remote, "rev-parse", "main")).isEqualTo(checkout.base());
    }

    @Test
    void commitsAreCollectedEvenIfTheAgentSwitchedBranch() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);
        TestGit.git(checkout.repo(), "checkout", "--quiet", "-b", "my-own-idea");
        Files.writeString(checkout.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(checkout.repo(), "Fix the greeting");

        assertThat(git.collect(checkout)).isEqualTo(1);
        git.push(TOKEN, HELLO, checkout);

        assertThat(TestGit.git(remote, "log", "--format=%s", "-1", BRANCH)).isEqualTo("Fix the greeting");
    }

    @Test
    void theHostNeverRunsTheAgentsHooksOrConfig() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);
        Path marker = temp.resolve("hook-ran");
        Files.writeString(checkout.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(checkout.repo(), "Fix the greeting");
        for (String hook : new String[] {"pre-push", "post-checkout", "reference-transaction"}) {
            Path script = checkout.repo().resolve(".git/hooks/" + hook);
            Files.writeString(script, "#!/bin/sh\ntouch '" + marker + "'\n");
            script.toFile().setExecutable(true);
        }
        TestGit.git(checkout.repo(), "config", "core.fsmonitor", "touch '" + marker + "'");
        TestGit.git(checkout.repo(), "config", "remote.origin.pushurl", temp.resolve("elsewhere.git").toString());

        git.collect(checkout);
        git.push(TOKEN, HELLO, checkout);

        assertThat(marker).doesNotExist();
        assertThat(temp.resolve("elsewhere.git")).doesNotExist();
        assertThat(TestGit.git(remote, "log", "--format=%s", "-1", BRANCH)).isEqualTo("Fix the greeting");
    }

    @Test
    void workSomeoneElsePushedMeanwhileIsNeverOverwritten() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Checkout second = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));
        Files.writeString(first.repo().resolve("a.txt"), "a\n");
        TestGit.commit(first.repo(), "First run");
        git.collect(first);
        git.push(TOKEN, HELLO, first);
        Files.writeString(second.repo().resolve("b.txt"), "b\n");
        TestGit.commit(second.repo(), "Second run");
        git.collect(second);

        assertThatThrownBy(() -> git.push(TOKEN, HELLO, second)).isInstanceOf(GitFailed.class).hasMessageContaining("git push failed");
        assertThat(TestGit.git(remote, "log", "--format=%s", "-1", BRANCH)).isEqualTo("First run");
    }

    // --- The kept copy ---

    @Test
    void aLaterCheckoutOnlyFetchesWhatIsNewIntoTheCopyTheDaemonKeeps() throws Exception {
        git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        assertThat(kept).isDirectory();
        Files.writeString(kept.resolve("still-here"), "");
        pushToMain("news.txt", "Something new");

        Checkout second = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));

        assertThat(second.repo().resolve("news.txt")).exists();
        assertThat(second.base()).isEqualTo(TestGit.git(remote, "rev-parse", "main"));
        assertThat(kept.resolve("still-here")).exists();
    }

    @Test
    void aKeptCopyThatIsBrokenIsThrownAwayAndFetchedAgain() throws Exception {
        git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(kept.resolve("HEAD"), "garbage\n");
        Files.writeString(kept.resolve("still-here"), "");

        Checkout second = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));

        assertThat(Files.readString(second.repo().resolve("README.md"))).isEqualTo("# Hello-World\n");
        assertThat(kept.resolve("still-here")).doesNotExist();
    }

    @Test
    void theAgentsCloneSharesNoFilesWithTheKeptCopy() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);

        try (var files = Files.walk(checkout.repo().resolve(".git/objects"))) {
            assertThat(files.filter(Files::isRegularFile).toList()).isNotEmpty()
                    .allSatisfy(file -> assertThat(Files.getAttribute(file, "unix:nlink")).isEqualTo(1));
        }
        assertThat(Files.readString(checkout.repo().resolve(".git/config"))).doesNotContain(kept.toString());
        assertThat(checkout.repo().resolve(".git/objects/info/alternates")).doesNotExist();
    }

    @Test
    void theCloneNamesGitHubAsItsOriginAndKnowsItsBranches() throws Exception {
        Checkout checkout = git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);

        assertThat(TestGit.git(checkout.repo(), "remote", "get-url", "origin")).isEqualTo(url + "/octocat/Hello-World.git");
        assertThat(TestGit.git(checkout.repo(), "rev-parse", "origin/main")).isEqualTo(checkout.base());
    }

    @Test
    void aBranchDeletedOnGitHubIsNotContinuedFromTheKeptCopy() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(first.repo().resolve("fix.txt"), "fixed\n");
        TestGit.commit(first.repo(), "Fix the greeting");
        git.collect(first);
        git.push(TOKEN, HELLO, first);
        assertThat(git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second"))).continued()).isTrue();
        TestGit.deleteBranches(remote, "geschaeftsfuehrer");

        Checkout third = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("third")));

        assertThat(third.continued()).isFalse();
        assertThat(third.repo().resolve("fix.txt")).doesNotExist();
    }

    @Test
    void twoReposWithTheSameNameUnderDifferentOwnersKeepSeparateCopies() throws Exception {
        TestGit.git(temp, "clone", "--quiet", "--bare", remote.toString(),
                Files.createDirectories(temp.resolve("github/other")).resolve("Hello-World.git").toString());

        git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        git.checkOut(TOKEN, new RepoRef("other", "Hello-World"), "main", BRANCH, Files.createDirectories(temp.resolve("second")));

        assertThat(kept).isDirectory();
        assertThat(temp.resolve("data/repos/other/Hello-World.git")).isDirectory();
    }

    /** Someone else pushes a commit to the default branch on GitHub. */
    private void pushToMain(String file, String message) throws Exception {
        Path work = temp.resolve("someone-else");
        TestGit.git(temp, "clone", "--quiet", remote.toString(), work.toString());
        Files.writeString(work.resolve(file), "new\n");
        TestGit.commit(work, message);
        TestGit.git(work, "push", "--quiet", "origin", "main");
    }

    @Test
    void aRepoThatCannotBeClonedFailsWithGitsOwnWords() {
        assertThatThrownBy(() -> git.checkOut(TOKEN, new RepoRef("octocat", "missing"), "main", BRANCH, runDir))
                .isInstanceOf(GitFailed.class)
                .hasMessageStartingWith("git fetch failed:")
                .hasMessageContaining("missing");
    }

    @Test
    void theTokenTravelsAsAnEnvironmentHeaderNeverInTheUrl() {
        Map<String, String> environment = GitWorkspace.environment(GitWorkspace.authentication(Optional.of("s3cret")));

        // base64("x-access-token:s3cret")
        assertThat(environment).containsEntry("GIT_CONFIG_KEY_1", "http.extraHeader")
                .containsEntry("GIT_CONFIG_VALUE_1", "Authorization: Basic eC1hY2Nlc3MtdG9rZW46czNjcmV0")
                .containsEntry("GIT_CONFIG_COUNT", "2");
        assertThat(GitWorkspace.authentication(Optional.empty())).isEmpty();
    }

    @Test
    void theDaemonsGitIgnoresTheDevelopersConfigAndIsStrictAboutBareRepos() {
        assertThat(GitWorkspace.environment(Map.of()))
                .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                .containsEntry("GIT_CONFIG_NOSYSTEM", "1")
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_CONFIG_COUNT", "1")
                .containsEntry("GIT_CONFIG_KEY_0", "safe.bareRepository")
                .containsEntry("GIT_CONFIG_VALUE_0", "explicit");
    }

    @Test
    void readsAFileAsItIsOnTheDefaultBranchWhateverTheRunsBranchHolds() throws Exception {
        Checkout first = git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("first")));
        Files.writeString(first.repo().resolve("README.md"), "changed by an agent\n");
        TestGit.commit(first.repo(), "Change the readme");
        git.collect(first);
        git.push(TOKEN, HELLO, first);
        git.checkOut(TOKEN, HELLO, "main", BRANCH, Files.createDirectories(temp.resolve("second")));

        assertThat(git.fileOn(HELLO, "main", "README.md")).contains("# Hello-World\n");
        assertThat(git.fileOn(HELLO, "main", "supabase/config.toml")).isEmpty();
    }

    @Test
    void screenshotsGoToABranchOfTheirOwnUnderTheRunAndEarlierRunsKeepTheirs() throws Exception {
        git.checkOut(TOKEN, HELLO, "main", BRANCH, runDir);
        Path seven = Files.createDirectories(temp.resolve("shots7"));
        Files.write(seven.resolve("home.png"), new byte[] {1, 2, 3});
        Path eight = Files.createDirectories(temp.resolve("shots8"));
        Files.write(eight.resolve("tips.png"), new byte[] {4, 5});

        git.pushScreenshots(TOKEN, HELLO, 7, List.of(seven.resolve("home.png")), "Agent", "agent@example.com");
        git.pushScreenshots(TOKEN, HELLO, 8, List.of(eight.resolve("tips.png")), "Agent", "agent@example.com");

        assertThat(TestGit.git(remote, "ls-tree", "-r", "--name-only", "geschaeftsfuehrer/screenshots").lines())
                .containsExactly("run-7/home.png", "run-8/tips.png");
        assertThat(TestGit.git(remote, "log", "--format=%an %s", "geschaeftsfuehrer/screenshots").lines())
                .containsExactly("Agent Screenshots from run 8", "Agent Screenshots from run 7");
    }
}
