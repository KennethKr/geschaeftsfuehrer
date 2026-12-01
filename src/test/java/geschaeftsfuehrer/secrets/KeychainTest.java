package geschaeftsfuehrer.secrets;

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
        assertThat(Keychain.output("geschaeftsfuehrer-no-such-command")).isEqualTo(Optional.empty());
    }

    @Test
    void aSecretIsFedToTheToolOnItsInputNotItsCommandLine(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        java.nio.file.Path received = temp.resolve("received");

        assertThat(Keychain.feed("add-generic-password -w s3cret\n", "sh", "-c", "cat > '" + received + "'")).isTrue();

        assertThat(java.nio.file.Files.readString(received)).isEqualTo("add-generic-password -w s3cret\n");
    }

    @Test
    void aToolThatFailsOrIsMissingStoresNothing() {
        assertThat(Keychain.feed("x", "sh", "-c", "cat > /dev/null; exit 3")).isFalse();
        assertThat(Keychain.feed("x", "geschaeftsfuehrer-no-such-command")).isFalse();
    }

    @Test
    void aServiceWithNothingStoredYieldsNoSecret() {
        assertThat(Keychain.read("geschaeftsfuehrer-test-nothing-stored-here")).isEqualTo(Optional.empty());
    }
}
