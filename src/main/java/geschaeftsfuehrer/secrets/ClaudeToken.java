package geschaeftsfuehrer.secrets;

import java.util.Optional;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The long-lived Claude subscription token that agents think with, from
 * {@code GESCHAEFTSFUEHRER_CLAUDE_TOKEN} or the keychain. Read when a run starts; never cache or log it.
 * Deliberately not a {@link TokenSource}: nothing that wants the GitHub token should be handed this one.
 */
@Component
public class ClaudeToken {

    private final Environment environment;

    ClaudeToken(Environment environment) {
        this.environment = environment;
    }

    public Optional<String> token() {
        return ConfiguredTokenSource.secret(environment, "geschaeftsfuehrer.claude", Keychain.CLAUDE_SERVICE);
    }
}
