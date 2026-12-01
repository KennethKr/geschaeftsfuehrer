package geschaeftsfuehrer.secrets;

import java.security.SecureRandom;
import java.util.HexFormat;

/** Values nobody can predict: for marking where a block of text ends, or tying a callback to its request. */
public final class Unguessable {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Unguessable() {}

    /** {@code bytes} random bytes, as twice as many hex digits. */
    public static String hex(int bytes) {
        byte[] random = new byte[bytes];
        RANDOM.nextBytes(random);
        return HexFormat.of().formatHex(random);
    }
}
