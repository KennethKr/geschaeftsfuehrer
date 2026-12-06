package geschaeftsfuehrer.run;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

/**
 * A key pair for adb, made for one run, so the phone of that run accepts only that run's agent.
 * adb keeps the private key as PEM and the public key in a format of its own.
 */
final class AdbKey {

    static final String PRIVATE = "adbkey";
    static final String PUBLIC = "adbkey.pub";

    private static final int BYTES = 256;

    private AdbKey() {}

    /** Writes a new pair into {@code folder} as {@link #PRIVATE} and {@link #PUBLIC}. */
    static void write(Path folder) throws IOException {
        KeyPair pair;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(BYTES * 8);
            pair = generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("This Java cannot make RSA keys", e);
        }
        Files.writeString(folder.resolve(PRIVATE), "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n");
        Files.writeString(folder.resolve(PUBLIC), publicKey((RSAPublicKey) pair.getPublic()) + " geschaeftsfuehrer\n");
    }

    /**
     * The public key as adb writes it: the modulus in 32-bit words, the inverse of its lowest word,
     * the modulus and R² mod n little-endian, and the exponent, all in Base64.
     */
    static String publicKey(RSAPublicKey key) {
        BigInteger n = key.getModulus();
        BigInteger word = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(word).modInverse(word).negate().mod(word);
        BigInteger rr = BigInteger.ONE.shiftLeft(BYTES * 8 * 2).mod(n);
        ByteBuffer struct = ByteBuffer.allocate(4 + 4 + BYTES + BYTES + 4).order(ByteOrder.LITTLE_ENDIAN);
        struct.putInt(BYTES / 4).putInt(n0inv.intValue()).put(littleEndian(n)).put(littleEndian(rr))
                .putInt(key.getPublicExponent().intValue());
        return Base64.getEncoder().encodeToString(struct.array());
    }

    private static byte[] littleEndian(BigInteger value) {
        byte[] bigEndian = value.toByteArray();
        byte[] little = new byte[BYTES];
        for (int i = 0; i < BYTES && i < bigEndian.length; i++) {
            little[i] = bigEndian[bigEndian.length - 1 - i];
        }
        return little;
    }
}
