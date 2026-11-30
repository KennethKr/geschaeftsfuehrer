package shiftlead.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import shiftlead.github.RepoRef;
import shiftlead.run.GitWorkspace.Checkout;
import shiftlead.run.GitWorkspace.GitFailed;

class GitWorkspaceTest {

    static final RepoRef HELLO = new RepoRef("octocat", "Hello-World");
    static final String BRANCH = "shiftlead/issue-42-run-7";
    static final shiftlead.github.TokenSource TOKEN = () -> Optional.of("test-token");

    @TempDir
    Path temp;

    Path remote;
    Path runDir;
    GitWorkspace git;

    @BeforeEach
    void remoteWithOneCommit() throws Exception {
        String url = TestGit.remote(temp.resolve("github"), "octocat", "Hello-World", "main");
        remote = temp.resolve("github/octocat/Hello-World.git");
        runDir = Files.createDirectories(temp.resolve("run"));
        git = new GitWorkspace(url);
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

    @Test
    void aRepoThatCannotBeClonedFailsWithGitsOwnWords() {
        assertThatThrownBy(() -> git.checkOut(TOKEN, new RepoRef("octocat", "missing"), "main", BRANCH, runDir))
                .isInstanceOf(GitFailed.class)
                .hasMessageStartingWith("git ls-remote failed:")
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
}
