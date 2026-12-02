package moe.pentyum.evernight.agent.interaction;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Issue opaque credentials. Each service keeps its own token scope, storage and lifetime. */
public final class SessionTokens {
    private static final SecureRandom RANDOM = new SecureRandom();

    private SessionTokens() {}

    public static String hex(int bytes) {
        return HexFormat.of().formatHex(randomBytes(bytes));
    }

    public static String base64Url(int bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(bytes));
    }

    private static byte[] randomBytes(int length) {
        if (length <= 0) throw new IllegalArgumentException("Expected a positive byte count");
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
