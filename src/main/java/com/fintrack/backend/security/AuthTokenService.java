package com.fintrack.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

@Service
public class AuthTokenService {

    public record AuthenticatedUser(Long id, String name, String role, String email) {}

    private final byte[] hmacKey;
    private static final long TOKEN_TTL_SECONDS = 30L * 24L * 3600L; // 30 days

    public AuthTokenService(
            @Value("${AUTH_TOKEN_SECRET:}") String configuredSecret,
            @Value("${spring.datasource.password:ledgerflow-default}") String dbSecret) {
        String material = (configuredSecret != null && !configuredSecret.isBlank())
            ? configuredSecret
            : ("LedgerFlow::HMAC::" + dbSecret);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            this.hmacKey = sha.digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to initialize HMAC key", e);
        }
    }

    public String issueToken(Long id, String name, String role, String email) {
        long exp = Instant.now().getEpochSecond() + TOKEN_TTL_SECONDS;
        String payload = id + "|" + encodeField(name) + "|" + encodeField(role) + "|" + encodeField(email) + "|" + exp;
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String sigB64 = sign(payloadB64);
        return payloadB64 + "." + sigB64;
    }

    public AuthenticatedUser requireUser(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required. Please sign in.");
        }
        String token = header.substring(7).trim();
        return verifyToken(token);
    }

    public AuthenticatedUser verifyToken(String token) {
        if (token == null || !token.contains(".")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid session token. Please sign in again.");
        }
        String[] parts = token.split("\\.", 2);
        String payloadB64 = parts[0];
        String sigB64 = parts[1];

        String expectedSig = sign(payloadB64);
        if (!MessageDigest.isEqual(sigB64.getBytes(StandardCharsets.UTF_8), expectedSig.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid session signature. Please sign in again.");
        }

        try {
            String raw = new String(Base64.getUrlDecoder().decode(payloadB64), StandardCharsets.UTF_8);
            String[] fields = raw.split("\\|", 5);
            if (fields.length != 5) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Malformed session token.");
            }
            Long id = Long.parseLong(fields[0]);
            String name = decodeField(fields[1]);
            String role = decodeField(fields[2]);
            String email = decodeField(fields[3]);
            long exp = Long.parseLong(fields[4]);

            if (Instant.now().getEpochSecond() > exp) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Session expired. Please sign in again.");
            }
            return new AuthenticatedUser(id, name, role, email);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Corrupt session token. Please sign in again.");
        }
    }

    public void assertOwner(AuthenticatedUser actor, String resourceOwner) {
        if (actor == null || resourceOwner == null || !actor.name().equalsIgnoreCase(resourceOwner.trim())) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Read-only access: signed in as " + (actor != null ? actor.name() : "unknown") +
                ", cannot modify " + resourceOwner + "'s records."
            );
        }
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception e) {
            throw new IllegalStateException("Token signing failure", e);
        }
    }

    private String encodeField(String val) {
        String s = val == null ? "" : val;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private String decodeField(String val) {
        return new String(Base64.getUrlDecoder().decode(val), StandardCharsets.UTF_8);
    }
}
