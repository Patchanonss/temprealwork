package io.meridian.merchant.operator;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.domain.OpaqueTokens;
import io.meridian.merchant.domain.PasswordHasher;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class OperatorService {
    public record SessionToken(String token, UUID operatorId, String email, Operator.Role role, Instant expiresAt) {}

    private static final Logger log = LoggerFactory.getLogger(OperatorService.class);
    private final OperatorStore store;
    private final PasswordHasher hasher;
    private final OpaqueTokens tokens;
    private final TransactionTemplate tx;
    private final byte[] opsSecret;
    private final boolean allowLegacyOpsSecret;
    private final int sessionTtlSeconds;
    private final String bootstrapEmail;
    private final String bootstrapPassword;

    public OperatorService(OperatorStore store, PasswordHasher hasher, OpaqueTokens tokens, TransactionTemplate tx,
                           @Value("${meridian.ops-secret}") String opsSecret,
                           @Value("${meridian.allow-legacy-ops-secret:true}") boolean allowLegacyOpsSecret,
                           @Value("${meridian.operator-session-ttl-seconds:28800}") int sessionTtlSeconds,
                           @Value("${meridian.bootstrap-admin-email:}") String bootstrapEmail,
                           @Value("${meridian.bootstrap-admin-password:}") String bootstrapPassword) {
        if (opsSecret.isBlank()) throw new IllegalArgumentException("Operations secret is required");
        if (sessionTtlSeconds <= 0) throw new IllegalArgumentException("Operator session TTL must be positive");
        this.store = store;
        this.hasher = hasher;
        this.tokens = tokens;
        this.tx = tx;
        this.opsSecret = opsSecret.getBytes(StandardCharsets.UTF_8);
        this.allowLegacyOpsSecret = allowLegacyOpsSecret;
        this.sessionTtlSeconds = sessionTtlSeconds;
        this.bootstrapEmail = bootstrapEmail;
        this.bootstrapPassword = bootstrapPassword;
    }

    @PostConstruct
    public void bootstrapAdmin() {
        if (bootstrapEmail != null && !bootstrapEmail.isBlank()
                && bootstrapPassword != null && !bootstrapPassword.isBlank()) {
            String normalized = normalizeEmail(bootstrapEmail);
            if (store.findByEmail(normalized).isEmpty()) {
                create(normalized, "Bootstrap Admin", Operator.Role.OPS_ADMIN, bootstrapPassword, "system-bootstrap");
                log.info("operator_bootstrapped email={}", normalized);
            }
        }
    }

    public Operator create(String email, String displayName, Operator.Role role, String password, String actorId) {
        String normalized = normalizeEmail(email);
        if (displayName == null || displayName.isBlank() || displayName.length() > 120 || role == null) {
            throw new DomainException("invalid_operator", "Valid email, display name and role required", 400);
        }
        String hash = hasher.hash(password);
        return tx.execute(t -> {
            Operator operator = store.create(UUID.randomUUID(), normalized, displayName.strip(), role, hash)
                    .orElseThrow(() -> new DomainException("operator_exists", "Operator email already exists", 409));
            store.audit(operator.id(), "CREATED", null, role, actorId);
            return operator;
        });
    }

    public SessionToken login(String email, String password) {
        String normalized = normalizeEmail(email);
        OperatorStore.StoredOperator stored = store.findByEmail(normalized)
                .orElseThrow(() -> new DomainException("unauthorized", "Invalid operator credentials", 401));
        if (!stored.operator().active() || !hasher.verify(password, stored.passwordHash())) {
            throw new DomainException("unauthorized", "Invalid operator credentials", 401);
        }
        String token = tokens.create("mdo_");
        OperatorStore.Session session = store.createSession(stored.operator().id(), tokens.hash(token), sessionTtlSeconds);
        return new SessionToken(token, stored.operator().id(), stored.operator().email(),
                stored.operator().role(), session.expiresAt());
    }

    public void logout(String token) {
        if (!tokens.valid("mdo_", token) || !store.revokeSession(tokens.hash(token))) {
            throw new DomainException("unauthorized", "Valid operator session required", 401);
        }
    }

    public OperatorPrincipal authenticate(String authorizationHeader, String legacyOpsSecretHeader) {
        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            String token = authorizationHeader.substring(7);
            if (!tokens.valid("mdo_", token)) {
                throw new DomainException("unauthorized", "Invalid operator session token", 401);
            }
            return store.authenticateSession(tokens.hash(token))
                    .orElseThrow(() -> new DomainException("unauthorized", "Invalid or expired operator session", 401));
        }
        if (allowLegacyOpsSecret && legacyOpsSecretHeader != null
                && MessageDigest.isEqual(opsSecret, legacyOpsSecretHeader.getBytes(StandardCharsets.UTF_8))) {
            return new OperatorPrincipal("legacy-ops", "legacy-ops@meridian.local", Operator.Role.OPS_ADMIN, true, null);
        }
        throw new DomainException("unauthorized", "Operations credentials required", 401);
    }

    public List<Operator> list() {
        return store.list();
    }

    public Operator get(UUID id) {
        return store.findById(id, false)
                .orElseThrow(() -> new DomainException("operator_not_found", "Operator not found", 404));
    }

    public Operator changeRole(UUID id, Operator.Role role, String actorId) {
        if (role == null) throw new DomainException("invalid_role", "Role required", 400);
        return tx.execute(t -> {
            Operator current = store.findById(id, true)
                    .orElseThrow(() -> new DomainException("operator_not_found", "Operator not found", 404));
            if (current.role() == role) return current;
            store.updateRole(id, role);
            store.audit(id, "ROLE_CHANGED", current.role(), role, actorId);
            return store.findById(id, false).orElseThrow();
        });
    }

    public Operator deactivate(UUID id, String actorId) {
        return tx.execute(t -> {
            Operator current = store.findById(id, true)
                    .orElseThrow(() -> new DomainException("operator_not_found", "Operator not found", 404));
            store.setActive(id, false);
            store.audit(id, "DEACTIVATED", current.role(), current.role(), actorId);
            return store.findById(id, false).orElseThrow();
        });
    }

    public List<OperatorStore.Audit> audit(UUID id) {
        get(id);
        return store.auditHistory(id);
    }

    private static String normalizeEmail(String value) {
        if (value == null) throw new DomainException("invalid_email", "Email required", 400);
        String email = value.strip().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new DomainException("invalid_email", "Valid email required", 400);
        }
        return email;
    }
}
