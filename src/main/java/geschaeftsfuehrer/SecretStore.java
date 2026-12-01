package geschaeftsfuehrer;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import geschaeftsfuehrer.github.Keychain;

/** Where secrets Geschäftsführer itself receives are kept: an app's private key. Never the database or a file. */
interface SecretStore {

    Optional<String> read(String name);

    /** False when the secret could not be stored. */
    boolean write(String name, String secret);

    /** The macOS login keychain. */
    final class InKeychain implements SecretStore {

        @Override
        public Optional<String> read(String name) {
            return Keychain.read(name);
        }

        @Override
        public boolean write(String name, String secret) {
            return Keychain.store(name, secret);
        }
    }

    /** Kept only for as long as Geschäftsführer runs. For tests, and for machines without a keychain. */
    final class InMemory implements SecretStore {

        private final Map<String, String> secrets = new ConcurrentHashMap<>();

        @Override
        public Optional<String> read(String name) {
            return Optional.ofNullable(secrets.get(name));
        }

        @Override
        public boolean write(String name, String secret) {
            secrets.put(name, secret);
            return true;
        }
    }
}
