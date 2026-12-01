package geschaeftsfuehrer.secrets;

import java.util.Optional;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The environment ({@code GESCHAEFTSFUEHRER_GITHUB_TOKEN}) wins, then the keychain.
 * Both are read on every call, so a rotated token is picked up without a restart.
 */
@Component
public class ConfiguredTokenSource implements TokenSource {

    private final Environment environment;

    ConfiguredTokenSource(Environment environment) {
        this.environment = environment;
    }

    @Override
    public Optional<String> token() {
        return secret(environment, "geschaeftsfuehrer.github", Keychain.GITHUB_SERVICE);
    }

    /** {@code <prefix>.token} if set, else the keychain service when {@code <prefix>.keychain} is on. */
    static Optional<String> secret(Environment environment, String prefix, String keychainService) {
        String configured = environment.getProperty(prefix + ".token", "");
        if (!configured.isBlank()) {
            return Optional.of(configured.strip());
        }
        if (environment.getRequiredProperty(prefix + ".keychain", Boolean.class)) {
            return Keychain.read(keychainService);
        }
        return Optional.empty();
    }
}
