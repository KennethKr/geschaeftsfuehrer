package shiftlead.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class KeychainTest {

    @Test
    void aSecretIsWhatTheCommandPrintsWithoutTheNewline() {
        assertThat(Keychain.output("sh", "-c", "echo s3cret")).contains("s3cret");
    }

    @Test
    void aFailingCommandYieldsNoSecretEvenIfItPrintedSomething() {
        assertThat(Keychain.output("sh", "-c", "echo not-a-secret; exit 44")).isEqualTo(Optional.empty());
    }

    @Test
    void aSilentCommandYieldsNoSecret() {
        assertThat(Keychain.output("sh", "-c", "exit 0")).isEqualTo(Optional.empty());
    }

    @Test
    void aMissingCommandYieldsNoSecret() {
        assertThat(Keychain.output("shiftlead-no-such-command")).isEqualTo(Optional.empty());
    }

    @Test
    void aServiceWithNothingStoredYieldsNoSecret() {
        assertThat(Keychain.read("shiftlead-test-nothing-stored-here")).isEqualTo(Optional.empty());
    }
}
