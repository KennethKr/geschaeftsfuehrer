package geschaeftsfuehrer.secrets;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;

/**
 * Signs the short-lived token with which a GitHub App proves who it is. GitHub hands out an
 * app's private key in PKCS#1, which Java does not read, so it is wrapped into PKCS#8 here.
 */
public final class AppKey {

    /** The DER encoding of "this is an RSA key", which PKCS#8 puts in front of a PKCS#1 key. */
    private static final byte[] RSA_ALGORITHM = {
            0x02, 0x01, 0x00, 0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01,
            0x01, 0x01, 0x05, 0x00};

    private AppKey() {}

    /**
     * A JSON Web Token for the app, good for nine minutes.
     *
     * @throws IllegalArgumentException when {@code pem} is not a usable RSA private key
     */
    public static String jwt(long appId, String pem, Instant now) {
        long seconds = now.getEpochSecond();
        // Issued a minute in the past, to forgive a clock that runs ahead of GitHub's.
        String claims = "{\"iat\":" + (seconds - 60) + ",\"exp\":" + (seconds + 540) + ",\"iss\":\"" + appId + "\"}";
        String signed = encode("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + encode(claims.getBytes(StandardCharsets.UTF_8));
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey(pem));
            signature.update(signed.getBytes(StandardCharsets.US_ASCII));
            return signed + "." + encode(signature.sign());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // Never the cause's message: it could quote the key.
            throw new IllegalArgumentException("The app's private key could not be read.");
        }
    }

    private static PrivateKey privateKey(String pem) throws GeneralSecurityException {
        boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").strip());
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs1 ? wrapped(der) : der));
    }

    /** PKCS#8: SEQUENCE { version 0, rsaEncryption, OCTET STRING { the PKCS#1 key } }. */
    private static byte[] wrapped(byte[] pkcs1) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(RSA_ALGORITHM);
        body.write(0x04);
        body.writeBytes(length(pkcs1.length));
        body.writeBytes(pkcs1);
        ByteArrayOutputStream key = new ByteArrayOutputStream();
        key.write(0x30);
        key.writeBytes(length(body.size()));
        key.writeBytes(body.toByteArray());
        return key.toByteArray();
    }

    /** A DER length: one byte up to 127, otherwise a count of bytes followed by the bytes. */
    private static byte[] length(int length) {
        if (length < 0x80) {
            return new byte[] {(byte) length};
        }
        if (length < 0x100) {
            return new byte[] {(byte) 0x81, (byte) length};
        }
        return new byte[] {(byte) 0x82, (byte) (length >> 8), (byte) length};
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
