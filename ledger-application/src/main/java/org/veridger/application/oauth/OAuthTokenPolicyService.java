// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.Shown;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository.PolicyRow;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.DurationText;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;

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
@RequiredArgsConstructor
public class OAuthTokenPolicyService {

    public static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(15);
    public static final Duration DEFAULT_REFRESH_TTL = Duration.ofDays(30);

    private static final Pattern DURATION_PATTERN = Pattern.compile("^([0-9]+)([smhd])$");

    /** Raw database row mapped to Java types; null durations mean "use local.yaml / built-in defaults". */
    public record StoredTokenPolicy(@Nullable Duration accessTokenTtl, @Nullable Duration refreshTokenTtl,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {

        public boolean overridden() {
            return accessTokenTtl != null && refreshTokenTtl != null;
        }

        /** The {@link Shown} of the two lifetimes, for the forms that change or clear them. */
        public String shown() {
            return Shown.of(accessTokenTtl, refreshTokenTtl);
        }
    }

    /** Effective policy resolved from the database override with fallback to {@code local.yaml} / built-in defaults. */
    public record EffectiveTokenPolicy(Duration accessTokenTtl, Duration refreshTokenTtl, boolean overridden,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {
    }

    private final OAuthTokenPolicyRepository repository;
    private final OwnerAuditWriter audit;
    private final Clock clock;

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
     * {@code owner_audit} ({@link OwnerAction#OAUTH_TTL_SET}). The stored policy has to be the one that the page showed
     * ({@code shown}, see {@link StoredTokenPolicy#shown}).
     */
    public StoredTokenPolicy updatePolicy(@Nullable String accessTtlText, @Nullable String refreshTtlText,
            @Nullable String shown, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor must not be null");
        Duration accessTtl = parseDuration("accessTokenTtl", accessTtlText);
        Duration refreshTtl = parseDuration("refreshTokenTtl", refreshTtlText);

        // Acquire Counter.OWNER_AUDIT lock first via recordFirst so concurrent policy updates serialize before reading `before`.
        String newLabel = DurationText.format(accessTtl) + "/" + DurationText.format(refreshTtl);
        Instant now = clock.instant();
        return audit.recordFirst(actor, OwnerAction.OAUTH_TTL_SET, "oauth-token-policy", () -> {
            PolicyRow before = repository.readPolicy();
            Shown.require(shown, toStored(before).shown(), "oauth-token-policy", "1");
            repository.updatePolicy(new OAuthTokenLifetimes(accessTtl, refreshTtl), actor.value(), now);
            return new ChangeOutcome(before, new StoredTokenPolicy(accessTtl, refreshTtl, actor.value(), now));
        }, outcome -> "old=" + formatPair(outcome.before()) + " new=" + newLabel).saved();
    }

    /**
     * Clears the database override so the MCP server falls back to {@code local.yaml} / built-in defaults, recording
     * the change in {@code owner_audit}. The stored policy has to be the one that the page showed, as for {@link #updatePolicy}.
     */
    public StoredTokenPolicy resetPolicy(@Nullable String shown, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor must not be null");
        Instant now = clock.instant();
        return audit.recordFirst(actor, OwnerAction.OAUTH_TTL_SET, "oauth-token-policy", () -> {
            PolicyRow before = repository.readPolicy();
            Shown.require(shown, toStored(before).shown(), "oauth-token-policy", "1");
            repository.updatePolicy(null, actor.value(), now);
            return new ChangeOutcome(before, new StoredTokenPolicy(null, null, actor.value(), now));
        }, outcome -> "old=" + formatPair(outcome.before()) + " new=config-default").saved();
    }

    private record ChangeOutcome(PolicyRow before, StoredTokenPolicy saved) {
    }

    /** Parses a positive compact duration string such as {@code 60s}, {@code 15m}, {@code 6h}, or {@code 30d}. */
    public static Duration parseDuration(String field, @Nullable String raw) {
        String normalized = VisibleText.token(raw).toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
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

    private static StoredTokenPolicy toStored(PolicyRow row) {
        Duration access = row.accessTtlSeconds() == null ? null : Duration.ofSeconds(row.accessTtlSeconds());
        Duration refresh = row.refreshTtlSeconds() == null ? null : Duration.ofSeconds(row.refreshTtlSeconds());
        return new StoredTokenPolicy(access, refresh, row.updatedBy(), row.updatedAt());
    }

    private static String formatPair(PolicyRow row) {
        if (row.accessTtlSeconds() == null || row.refreshTtlSeconds() == null) {
            return "config-default";
        }
        return DurationText.format(Duration.ofSeconds(row.accessTtlSeconds())) + "/"
                + DurationText.format(Duration.ofSeconds(row.refreshTtlSeconds()));
    }
}
