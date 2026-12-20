package io.meridian.financial.identity;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

@Component
public class OpaqueTokens {
    private final SecureRandom random = new SecureRandom();

    public String create(String prefix) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
    }

    public boolean valid(String prefix, String token) {
        return token != null && token.startsWith(prefix)
                && token.substring(prefix.length()).matches("[A-Za-z0-9_-]{43}");
    }

    public String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
