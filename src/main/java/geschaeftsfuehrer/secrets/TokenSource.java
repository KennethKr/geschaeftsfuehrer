package geschaeftsfuehrer.secrets;

import java.util.Optional;

/** Supplies the GitHub token at the moment it is needed. Never cache or log what it returns. */
@FunctionalInterface
public interface TokenSource {

    Optional<String> token();
}
