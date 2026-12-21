// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * Owner management and live database verification of project-scoped CI upload tokens ({@code vdu_}).
 * Plaintext tokens are returned once at issuance and never persisted; only SHA-256 digests and an 8-character
 * display prefix are kept.
 */
@Service
@Transactional
public class CiTokenService {

    public static final int DEFAULT_TTL_DAYS = 30;
    public static final int MIN_TTL_DAYS = 1;
    public static final int MAX_TTL_DAYS = 90;
    public static final int MAX_LABEL_LENGTH = 120;
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final int PREFIX_CHARS = 8;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Input to issue a project CI upload token (milestone optional; ttlDays defaults to 30, 1..90). */
    public record IssueCommand(String projectId, @Nullable String milestoneId, String label, @Nullable Integer ttlDays) {
    }

    /** Issuance result containing the stored metadata and the one-time plaintext {@code vdu_} token. */
    public record IssuedToken(CiToken token, String rawToken) {
    }

    private final CiTokenRepository tokens;
    private final ProjectRepository projects;
    private final MilestoneRepository milestones;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CiTokenService(CiTokenRepository tokens, ProjectRepository projects, MilestoneRepository milestones,
            OwnerAuditWriter audit, Clock clock) {
        this.tokens = tokens;
        this.projects = projects;
        this.milestones = milestones;
        this.audit = audit;
        this.clock = clock;
    }

    public IssuedToken issue(@Nullable IssueCommand command, OwnerIdentity actor) {
        if (command == null) {
            throw ValidationException.invalid("ci_token", ValidationReason.REQUIRED);
        }
        ProjectId projectId = ProjectId.of(command.projectId());
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        String milestoneId = normalizeOptionalMilestone(projectId, command.milestoneId());
        String label = validateLabel(command.label());
        int ttlDays = command.ttlDays() == null ? DEFAULT_TTL_DAYS : command.ttlDays();
        if (ttlDays < MIN_TTL_DAYS || ttlDays > MAX_TTL_DAYS) {
            throw ValidationException.invalid("ttl_days", ValidationReason.OUT_OF_RANGE,
                    Integer.toString(MIN_TTL_DAYS), Integer.toString(MAX_TTL_DAYS));
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = now.plus(Duration.ofDays(ttlDays));
        String tokenId = randomTokenId();
        String randomSecret = randomUrlSecret();
        String rawToken = CiToken.PREFIX + randomSecret;
        String displayPrefix = CiToken.PREFIX + randomSecret.substring(0, PREFIX_CHARS);
        String tokenHash = Sha256.ofText(rawToken).hex();

        CiToken stored = new CiToken(tokenId, projectId.value(), milestoneId, label, displayPrefix, tokenHash,
                CiToken.UPLOAD_SCOPE, actor.value(), now, expiresAt, null, null, null);
        audit.recordFirst(actor, OwnerAction.CI_TOKEN_ISSUE, tokenId + "|" + projectId.value(), () -> {
            tokens.insert(stored);
            return stored;
        }, _ -> "label=" + label + " prefix=" + displayPrefix + " ttl_days=" + ttlDays
                + (milestoneId == null ? "" : " milestone=" + milestoneId));
        return new IssuedToken(stored, rawToken);
    }

    public void revoke(@Nullable String tokenId, OwnerIdentity actor) {
        if (tokenId == null || tokenId.isBlank()) {
            throw ValidationException.invalid("token_id", ValidationReason.REQUIRED);
        }
        String trimmed = tokenId.strip();
        CiToken existing = tokens.findById(trimmed)
                .filter(token -> !token.isRevoked())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("ci_token", trimmed)));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        audit.recordFirst(actor, OwnerAction.CI_TOKEN_REVOKE, existing.id() + "|" + existing.projectId(), () -> {
            if (!tokens.revoke(existing.id(), now, actor.value())) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("ci_token", trimmed));
            }
            return existing.id();
        }, ignored -> "label=" + existing.label() + " prefix=" + existing.tokenPrefix());
    }

    @Transactional(readOnly = true)
    public List<CiToken> listByProject(String projectId) {
        ProjectId id = ProjectId.of(projectId);
        return tokens.listByProject(id.value());
    }

    @Transactional(readOnly = true)
    public List<CiToken> listAll(int limit) {
        return tokens.listAll(Math.clamp(limit, 1, 500));
    }

    @Transactional(readOnly = true)
    public Optional<CiToken> findById(@Nullable String tokenId) {
        if (tokenId == null || tokenId.isBlank()) {
            return Optional.empty();
        }
        return tokens.findById(tokenId.strip());
    }

    /**
     * Authenticates a presented {@code vdu_} upload token against the database and updates {@code last_used_at}
     * (without recording any client IP address).
     */
    public Optional<CiCaller> authenticate(@Nullable String rawToken) {
        if (rawToken == null || !rawToken.startsWith(CiToken.PREFIX) || rawToken.length() < 20) {
            return Optional.empty();
        }
        String hash = Sha256.ofText(rawToken).hex();
        Optional<CiToken> found = tokens.findByTokenHash(hash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        CiToken token = found.orElseThrow();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!token.isLive(now) || !tokens.touchLastUsed(token.id(), now)) {
            return Optional.empty();
        }
        return Optional.of(new CiCaller(token.authorId(), token.id(), token.projectId(), token.milestoneId(),
                false, null, null, null, false));
    }

    private @Nullable String normalizeOptionalMilestone(ProjectId projectId, @Nullable String milestoneId) {
        if (milestoneId == null || milestoneId.isBlank()) {
            return null;
        }
        String trimmed = milestoneId.strip();
        MilestoneRepository.Stored found = milestones.findById(projectId.value(), trimmed)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", trimmed)));
        return found.id();
    }

    private static String validateLabel(@Nullable String label) {
        if (label == null || label.isBlank()) {
            throw ValidationException.invalid("label", ValidationReason.REQUIRED);
        }
        String trimmed = label.strip();
        if (trimmed.length() > MAX_LABEL_LENGTH) {
            throw ValidationException.invalid("label", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_LABEL_LENGTH));
        }
        return trimmed;
    }

    private String randomTokenId() {
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return "ct_" + HexFormat.of().formatHex(bytes);
    }

    private String randomUrlSecret() {
        byte[] bytes = new byte[TOKEN_RANDOM_BYTES];
        random.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }
}
