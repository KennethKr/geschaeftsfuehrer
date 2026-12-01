package geschaeftsfuehrer.secrets;

import java.util.Optional;

/**
 * Supplies the token to act with, for things belonging to an owner, at the moment it is
 * needed. A personal token is the same for every owner; an app has one per installation.
 */
@FunctionalInterface
public interface Credentials {

    Optional<String> token(String owner);
}
