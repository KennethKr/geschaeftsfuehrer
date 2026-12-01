package geschaeftsfuehrer.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class AppKeyTest {

    static KeyPair keys;

    @BeforeAll
    public static void generateAKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    /** The key as GitHub hands it out: PKCS#1, which Java cannot read as it is. */
    public static String githubPem() {
        byte[] pkcs8 = keys.getPrivate().getEncoded();
        // An RSA key in PKCS#8 is a fixed 26-byte wrapper around the PKCS#1 key.
        byte[] pkcs1 = Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
        return "-----BEGIN RSA PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(pkcs1)
                + "\n-----END RSA PRIVATE KEY-----\n";
    }

    static String pkcs8Pem() {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(keys.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @Test
    void signsATokenThatProvesWhichAppIsAsking() throws Exception {
        Instant now = Instant.parse("2026-11-30T12:00:00Z");

        String jwt = AppKey.jwt(1234567, githubPem(), now);

        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);
        assertThat(decode(parts[0])).isEqualTo("{\"alg\":\"RS256\",\"typ\":\"JWT\"}");
        // Issued a minute in the past, to forgive a clock that runs ahead of GitHub's, and good for nine minutes.
        assertThat(decode(parts[1])).isEqualTo("{\"iat\":" + (now.getEpochSecond() - 60)
                + ",\"exp\":" + (now.getEpochSecond() + 540) + ",\"iss\":\"1234567\"}");
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(keys.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        assertThat(jwt).doesNotContain("=").doesNotContain("+").doesNotContain("/");
    }

    @Test
    void readsAKeyInEitherFormAndSignsTheSame() {
        Instant now = Instant.parse("2026-11-30T12:00:00Z");

        assertThat(AppKey.jwt(7, pkcs8Pem(), now)).isEqualTo(AppKey.jwt(7, githubPem(), now));
        assertThat(AppKey.jwt(7, githubPem().replace("\n", "\r\n"), now)).isEqualTo(AppKey.jwt(7, githubPem(), now));
    }

    @Test
    void somethingThatIsNotAKeyIsRefusedWithoutEchoingIt() {
        assertThatThrownBy(() -> AppKey.jwt(7, "not a key at all", Instant.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The app's private key could not be read.")
                .hasMessageNotContaining("not a key at all");
        assertThatThrownBy(() -> AppKey.jwt(7, "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----", Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String decode(String part) {
        return new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8);
    }
}
