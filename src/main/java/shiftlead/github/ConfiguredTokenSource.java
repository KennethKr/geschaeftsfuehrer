package shiftlead.github;

import java.util.Optional;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The environment ({@code SHIFTLEAD_GITHUB_TOKEN}) wins, then the keychain.
 * Both are read on every call, so a rotated token is picked up without a restart.
 */
@Component
class ConfiguredTokenSource implements TokenSource {

    private final Environment environment;

    ConfiguredTokenSource(Environment environment) {
        this.environment = environment;
    }

    @Override
    public Optional<String> token() {
        String configured = environment.getProperty("shiftlead.github.token", "");
        if (!configured.isBlank()) {
            return Optional.of(configured.strip());
        }
        if (environment.getRequiredProperty("shiftlead.github.keychain", Boolean.class)) {
            return Keychain.read(Keychain.GITHUB_SERVICE);
        }
        return Optional.empty();
    }
}
