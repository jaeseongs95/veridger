// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository.PolicyRow;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Manages the optional database-backed OAuth 2.1 access and refresh token lifetime policy configured from the admin
 * console ({@code /oauth}) and read dynamically by the MCP server without restart.
 *
 * <p>Precedence: when the database singleton row stores non-null lifetimes, those values take precedence over
 * {@code ledger.mcp.oauth.access-token-ttl} and {@code ledger.mcp.oauth.refresh-token-ttl} in {@code local.yaml}. When
 * unset (null), the MCP server falls back to its {@code local.yaml} configuration (default {@code 15m} / {@code 30d}).
 * Updates apply only to newly issued or refreshed tokens; existing access tokens and token families retain their
 * already-issued expiration.
 */
@Service
@Transactional
public class OAuthTokenPolicyService {

    public static final Duration MIN_ACCESS_TTL = Duration.ofMinutes(1);
    public static final Duration MAX_ACCESS_TTL = Duration.ofHours(24);
    public static final Duration MIN_REFRESH_TTL = Duration.ofMinutes(5);
    public static final Duration MAX_REFRESH_TTL = Duration.ofDays(365);
    public static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(15);
    public static final Duration DEFAULT_REFRESH_TTL = Duration.ofDays(30);

    private static final Pattern DURATION_PATTERN = Pattern.compile("^([0-9]+)([smhd])$");

    /** Raw database row mapped to Java types; null durations mean "use local.yaml / built-in defaults". */
    public record StoredTokenPolicy(@Nullable Duration accessTokenTtl, @Nullable Duration refreshTokenTtl,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {

        public boolean overridden() {
            return accessTokenTtl != null && refreshTokenTtl != null;
        }
    }

    /** Effective policy resolved from the database override with fallback to {@code local.yaml} / built-in defaults. */
    public record EffectiveTokenPolicy(Duration accessTokenTtl, Duration refreshTokenTtl, boolean overridden,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {
    }

    private final OAuthTokenPolicyRepository repository;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    public OAuthTokenPolicyService(OAuthTokenPolicyRepository repository, OwnerAuditWriter audit, Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public StoredTokenPolicy currentStoredPolicy() {
        return toStored(repository.readPolicy());
    }

    @Transactional(readOnly = true)
    public EffectiveTokenPolicy resolveEffective(Duration fallbackAccessTtl, Duration fallbackRefreshTtl) {
        Objects.requireNonNull(fallbackAccessTtl, "fallbackAccessTtl must not be null");
        Objects.requireNonNull(fallbackRefreshTtl, "fallbackRefreshTtl must not be null");
        StoredTokenPolicy stored = toStored(repository.readPolicy());
        Duration access = stored.accessTokenTtl();
        Duration refresh = stored.refreshTokenTtl();
        if (access != null && refresh != null) {
            return new EffectiveTokenPolicy(access, refresh, true, stored.updatedBy(), stored.updatedAt());
        }
        return new EffectiveTokenPolicy(fallbackAccessTtl, fallbackRefreshTtl, false,
                stored.updatedBy(), stored.updatedAt());
    }

    /**
     * Validates and saves new OAuth access and refresh token lifetimes, recording the previous and new values in
     * {@code owner_audit} ({@link OwnerAction#OAUTH_TTL_SET}).
     */
    public StoredTokenPolicy updatePolicy(@Nullable String accessTtlText, @Nullable String refreshTtlText, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor must not be null");
        Duration accessTtl = parseDuration("accessTokenTtl", accessTtlText);
        Duration refreshTtl = parseDuration("refreshTokenTtl", refreshTtlText);
        if (accessTtl.compareTo(MIN_ACCESS_TTL) < 0 || accessTtl.compareTo(MAX_ACCESS_TTL) > 0) {
            throw ValidationException.invalid("accessTokenTtl", ValidationReason.OUT_OF_RANGE,
                    formatDuration(MIN_ACCESS_TTL), formatDuration(MAX_ACCESS_TTL));
        }
        if (refreshTtl.compareTo(MIN_REFRESH_TTL) < 0 || refreshTtl.compareTo(MAX_REFRESH_TTL) > 0) {
            throw ValidationException.invalid("refreshTokenTtl", ValidationReason.OUT_OF_RANGE,
                    formatDuration(MIN_REFRESH_TTL), formatDuration(MAX_REFRESH_TTL));
        }
        if (refreshTtl.compareTo(accessTtl) <= 0) {
            throw ValidationException.invalid("refreshTokenTtl", ValidationReason.MUST_EXCEED,
                    formatDuration(accessTtl));
        }

        // Acquire Counter.OWNER_AUDIT lock first via recordFirst so concurrent policy updates serialize before reading `before`.
        String newLabel = formatDuration(accessTtl) + "/" + formatDuration(refreshTtl);
        Instant now = clock.instant();
        return audit.recordFirst(actor, OwnerAction.OAUTH_TTL_SET, "oauth-token-policy", () -> {
            PolicyRow before = repository.readPolicy();
            repository.updatePolicy(Math.toIntExact(accessTtl.getSeconds()), Math.toIntExact(refreshTtl.getSeconds()),
                    actor.value(), now);
            return new ChangeOutcome(before, new StoredTokenPolicy(accessTtl, refreshTtl, actor.value(), now));
        }, outcome -> "old=" + formatPair(outcome.before()) + " new=" + newLabel).saved();
    }

    /**
     * Clears the database override so the MCP server falls back to {@code local.yaml} / built-in defaults, recording
     * the change in {@code owner_audit}.
     */
    public StoredTokenPolicy resetPolicy(OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor must not be null");
        Instant now = clock.instant();
        return audit.recordFirst(actor, OwnerAction.OAUTH_TTL_SET, "oauth-token-policy", () -> {
            PolicyRow before = repository.readPolicy();
            repository.updatePolicy(null, null, actor.value(), now);
            return new ChangeOutcome(before, new StoredTokenPolicy(null, null, actor.value(), now));
        }, outcome -> "old=" + formatPair(outcome.before()) + " new=config-default").saved();
    }

    private record ChangeOutcome(PolicyRow before, StoredTokenPolicy saved) {
    }

    /** Parses a positive compact duration string such as {@code 60s}, {@code 15m}, {@code 6h}, or {@code 30d}. */
    public static Duration parseDuration(String field, @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        Matcher matcher = DURATION_PATTERN.matcher(normalized);
        if (!matcher.matches()) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_DURATION);
        }
        long amount;
        try {
            amount = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_DURATION, e);
        }
        if (amount <= 0) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_POSITIVE);
        }
        char unit = matcher.group(2).charAt(0);
        long multiplier = switch (unit) {
            case 's' -> 1L;
            case 'm' -> 60L;
            case 'h' -> 3600L;
            case 'd' -> 86_400L;
            default -> throw ValidationException.invalid(field, ValidationReason.MUST_BE_DURATION);
        };
        try {
            long seconds = Math.multiplyExact(amount, multiplier);
            return Duration.ofSeconds(seconds);
        } catch (ArithmeticException e) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_DURATION, e);
        }
    }

    /** Formats a positive whole-second duration concisely using the largest exact unit ({@code d}, {@code h}, {@code m}, {@code s}). */
    public static String formatDuration(Duration duration) {
        Objects.requireNonNull(duration, "duration must not be null");
        long seconds = duration.getSeconds();
        if (seconds > 0 && seconds % 86_400L == 0) {
            return (seconds / 86_400L) + "d";
        }
        if (seconds > 0 && seconds % 3600L == 0) {
            return (seconds / 3600L) + "h";
        }
        if (seconds > 0 && seconds % 60L == 0) {
            return (seconds / 60L) + "m";
        }
        return seconds + "s";
    }

    private static StoredTokenPolicy toStored(PolicyRow row) {
        Duration access = row.accessTtlSeconds() == null ? null : Duration.ofSeconds(row.accessTtlSeconds());
        Duration refresh = row.refreshTtlSeconds() == null ? null : Duration.ofSeconds(row.refreshTtlSeconds());
        return new StoredTokenPolicy(access, refresh, row.updatedBy(), row.updatedAt());
    }

    private static String formatPair(PolicyRow row) {
        if (row.accessTtlSeconds() == null || row.refreshTtlSeconds() == null) {
            return "config-default";
        }
        return formatDuration(Duration.ofSeconds(row.accessTtlSeconds())) + "/"
                + formatDuration(Duration.ofSeconds(row.refreshTtlSeconds()));
    }
}
