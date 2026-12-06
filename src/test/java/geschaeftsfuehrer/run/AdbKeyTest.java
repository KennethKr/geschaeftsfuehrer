package geschaeftsfuehrer.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdbKeyTest {

    @TempDir
    Path temp;

    @Test
    void writesAPrivateKeyAdbCanReadAndItsPublicKeyInAdbsOwnFormat() throws Exception {
        AdbKey.write(temp);

        String pem = Files.readString(temp.resolve("adbkey"));
        assertThat(pem).startsWith("-----BEGIN PRIVATE KEY-----\n").endsWith("-----END PRIVATE KEY-----\n");
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", ""));
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));

        String[] pub = Files.readString(temp.resolve("adbkey.pub")).strip().split(" ");
        assertThat(pub[1]).isEqualTo("geschaeftsfuehrer");
        ByteBuffer struct = ByteBuffer.wrap(Base64.getDecoder().decode(pub[0])).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(struct.capacity()).isEqualTo(524);
        assertThat(struct.getInt()).as("modulus length in words").isEqualTo(64);
        int n0inv = struct.getInt();
        byte[] modulus = new byte[256];
        struct.get(modulus);
        byte[] rr = new byte[256];
        struct.get(rr);
        assertThat(struct.getInt()).as("exponent").isEqualTo(65537);

        BigInteger n = bigEndian(modulus);
        BigInteger word = BigInteger.ONE.shiftLeft(32);
        assertThat(n).isEqualTo(key.getModulus());
        assertThat(n.multiply(BigInteger.valueOf(Integer.toUnsignedLong(n0inv))).mod(word))
                .as("n * n0inv is -1 mod 2^32").isEqualTo(word.subtract(BigInteger.ONE));
        assertThat(bigEndian(rr)).isEqualTo(BigInteger.ONE.shiftLeft(4096).mod(n));
    }

    @Test
    void everyRunGetsADifferentKey() throws Exception {
        Path one = Files.createDirectories(temp.resolve("one"));
        Path two = Files.createDirectories(temp.resolve("two"));

        AdbKey.write(one);
        AdbKey.write(two);

        assertThat(Files.readString(one.resolve("adbkey.pub"))).isNotEqualTo(Files.readString(two.resolve("adbkey.pub")));
    }

    private static BigInteger bigEndian(byte[] littleEndian) {
        byte[] big = new byte[littleEndian.length + 1];
        for (int i = 0; i < littleEndian.length; i++) {
            big[big.length - 1 - i] = littleEndian[i];
        }
        return new BigInteger(big);
    }
}
