// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;

/**
 * Owner management for vendor-neutral project CI OIDC trust policies ({@code test_oidc_trust}).
 *
 * <p>No vendor name or vendor-specific claim name is hard-coded here. Every policy evaluates generic claim rules;
 * enabling {@code test_sync} requires at least one exact-match claim rule explicitly flagged by the owner as a
 * protected condition ({@code protectedFlag = 1}). A paused policy can be activated again; a revoked one is over, as a revoked
 * upload token is, and no change finds it.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class OidcTrustService {

    public static final int MAX_LABEL_LENGTH = 120;
    public static final int MAX_ISSUER_LENGTH = 500;
    public static final int MAX_AUDIENCE_LENGTH = 300;
    public static final int MAX_SUBJECT_LENGTH = 500;
    public static final int MAX_CLAIM_NAME_LENGTH = 120;
    public static final int MAX_CLAIM_VALUE_LENGTH = 500;
    public static final int MAX_CLAIM_RULES = 20;

    private static final Set<String> RESERVED_CLAIMS = Set.of("iss", "aud", "exp", "nbf", "iat", "jti");

    /** Stored JSON shape of one claim rule inside {@code test_oidc_trust.claim_rules_json}. */
    private record StoredClaimRule(String claim, String match, String expected, int protectedFlag) {
    }

    /** Input to create or update a project OIDC trust policy. */
    public record SavePolicyCommand(@Nullable String projectId, @Nullable String label, @Nullable String issuer,
            @Nullable String audience, @Nullable String subjectPattern, @Nullable List<@Nullable OidcClaimRule> claimRules,
            boolean allowSync,
            boolean allowPrivateJwks, @Nullable String refClaim, @Nullable String commitClaim,
            @Nullable OidcTrustState state) {
    }

    private final OidcTrustRepository trusts;
    private final CiExchangeTokenRepository exchanges;
    private final ProjectRepository projects;
    private final LedgerJson json;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    /**
     * Creates a policy. {@code reauthentication} runs as the last check inside the transaction, here and in the other changes of a
     * policy: it spends the owner's proof, or throws when there is none, and a change that is refused for what it says keeps the
     * proof.
     */
    public OidcTrustPolicy create(@Nullable SavePolicyCommand command, OwnerIdentity actor, Runnable reauthentication) {
        ValidatedPolicy validated = validate(command, true);
        ProjectId projectId = ProjectId.of(validated.projectId());
        if (!projects.existsById(projectId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String id = randomPolicyId();
        OidcTrustState state = validated.state() == null ? OidcTrustState.ACTIVE : validated.state();
        PolicyRow row = new PolicyRow(id, projectId.value(), validated.label(), validated.issuer(),
                validated.audience(), validated.subjectPattern(), serializeRules(validated.claimRules()),
                validated.allowSync() ? 1 : 0, validated.allowPrivateJwks() ? 1 : 0, validated.refClaim(),
                validated.commitClaim(), state, 0L, actor.value(), now, actor.value(), now);
        audit.recordFirst(actor, OwnerAction.OIDC_TRUST_SET, id + "|" + projectId.value(), () -> {
            trusts.insert(row);
            reauthentication.run();
            return row;
        }, _ -> "action=created issuer=" + validated.issuer() + " allow_sync=" + validated.allowSync()
                + " state=" + state.name());
        return toModel(row);
    }

    /**
     * Changes a policy. The exchange tokens it issued were issued for the tokens that it accepted, so a policy that accepts other
     * tokens than before, allows less or is no longer active revokes them; a new label or metadata claim leaves them live.
     */
    public OidcTrustPolicy update(@Nullable String policyId, @Nullable SavePolicyCommand command, long expectedVersion,
            OwnerIdentity actor, Runnable reauthentication) {
        PolicyRow existing = requireUnrevoked(policyId);
        ValidatedPolicy validated = validate(command, false);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        OidcTrustState nextState = validated.state() == null ? existing.state() : validated.state();
        PolicyRow next = new PolicyRow(existing.id(), existing.projectId(), validated.label(), validated.issuer(),
                validated.audience(), validated.subjectPattern(), serializeRules(validated.claimRules()),
                validated.allowSync() ? 1 : 0, validated.allowPrivateJwks() ? 1 : 0, validated.refClaim(),
                validated.commitClaim(), nextState, existing.version() + 1, existing.createdBy(),
                existing.createdAt(), actor.value(), now);
        audit.recordFirst(actor, OwnerAction.OIDC_TRUST_SET, existing.id() + "|" + existing.projectId(), () -> {
            if (!trusts.update(next, expectedVersion)) {
                long currentVersion = trusts.findById(existing.id()).map(PolicyRow::version).orElse(-1L);
                throw Rows.versionConflict("oidc_trust", existing.id(), expectedVersion, currentVersion);
            }
            reauthentication.run();
            if (nextState != OidcTrustState.ACTIVE || revokesIssued(toModel(existing), toModel(next))) {
                exchanges.revokeByTrustId(existing.id(), now);
            }
            return next;
        }, _ -> "action=updated issuer=" + validated.issuer() + " allow_sync=" + validated.allowSync()
                + " state=" + nextState.name());
        return toModel(next);
    }

    /**
     * True when {@code next} withdraws a permission of {@code existing} or accepts other tokens. Whether a new pattern accepts fewer
     * tokens than the old one is not decided: any other issuer, audience, subject pattern or claim rule counts.
     */
    private static boolean revokesIssued(OidcTrustPolicy existing, OidcTrustPolicy next) {
        return existing.allowsSync() && !next.allowsSync()
                || existing.allowsPrivateJwks() && !next.allowsPrivateJwks()
                || !Objects.equals(existing.issuer(), next.issuer())
                || !Objects.equals(existing.audience(), next.audience())
                || !Objects.equals(existing.subjectPattern(), next.subjectPattern())
                || !Objects.equals(existing.claimRules(), next.claimRules());
    }

    public OidcTrustPolicy setState(@Nullable String policyId, @Nullable OidcTrustState nextState, long expectedVersion,
            OwnerIdentity actor, Runnable reauthentication) {
        PolicyRow existing = requireUnrevoked(policyId);
        if (nextState == null) {
            throw ValidationException.invalid("state", ValidationReason.REQUIRED);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        audit.recordFirst(actor, OwnerAction.OIDC_TRUST_SET, existing.id() + "|" + existing.projectId(), () -> {
            if (!trusts.updateState(existing.id(), nextState, expectedVersion, actor.value(), now)) {
                long currentVersion = trusts.findById(existing.id()).map(PolicyRow::version).orElse(-1L);
                throw Rows.versionConflict("oidc_trust", existing.id(), expectedVersion, currentVersion);
            }
            reauthentication.run();
            if (nextState != OidcTrustState.ACTIVE) {
                exchanges.revokeByTrustId(existing.id(), now);
            }
            return nextState;
        }, state -> "action=state_changed state=" + state.name());
        return toModel(trusts.findById(existing.id()).orElseThrow());
    }

    @Transactional(readOnly = true)
    public List<OidcTrustPolicy> listByProject(String projectId) {
        ProjectId id = ProjectId.of(projectId);
        return trusts.listByProject(id.value()).stream().map(this::toModel).toList();
    }

    @Transactional(readOnly = true)
    public List<OidcTrustPolicy> listActiveByProjectAndIssuer(String projectId, String issuer) {
        return trusts.listActiveByProjectAndIssuer(projectId, issuer).stream().map(this::toModel).toList();
    }

    @Transactional(readOnly = true)
    public List<OidcTrustPolicy> listAll(int limit) {
        return trusts.listAll(Math.clamp(limit, 1, 500)).stream().map(this::toModel).toList();
    }

    @Transactional(readOnly = true)
    public Optional<OidcTrustPolicy> findById(@Nullable String policyId) {
        String id = VisibleText.token(policyId);
        return id.isEmpty() ? Optional.empty() : trusts.findById(id).map(this::toModel);
    }

    /** Suggests the default audience string {@code veridger:<serverId>} from a configured server URL or fallback host. */
    public static String defaultAudience(@Nullable String publicUrl) {
        try {
            String host = new URI(VisibleText.token(publicUrl)).getHost();
            return host == null ? "veridger:ledger" : "veridger:" + host.toLowerCase(Locale.ROOT);
        } catch (URISyntaxException ignored) {
            return "veridger:ledger";
        }
    }

    private record ValidatedPolicy(@Nullable String projectId, String label, String issuer, String audience,
            String subjectPattern, List<OidcClaimRule> claimRules, boolean allowSync, boolean allowPrivateJwks,
            @Nullable String refClaim, @Nullable String commitClaim, @Nullable OidcTrustState state) {
    }

    private static ValidatedPolicy validate(@Nullable SavePolicyCommand command, boolean requireProject) {
        if (command == null) {
            throw ValidationException.invalid("oidc_trust", ValidationReason.REQUIRED);
        }
        String projectId = requireProject ? ProjectId.of(command.projectId()).value() : command.projectId();
        String label = VisibleText.text("label", command.label(), false, true, MAX_LABEL_LENGTH);
        if (label == null) {
            throw ValidationException.invalid("label", ValidationReason.REQUIRED);
        }
        String issuer = validateHttpsIssuer(command.issuer());
        String audience = requireText("audience", command.audience(), MAX_AUDIENCE_LENGTH);
        String subjectPattern = requireText("subject_pattern", command.subjectPattern(), MAX_SUBJECT_LENGTH);
        List<OidcClaimRule> rules = validateClaimRules(command.claimRules());
        if (GlobMatcher.isWildcardOnly(subjectPattern) && rules.stream().allMatch(OidcTrustService::acceptsEveryValue)) {
            throw ValidationException.invalid("subject_pattern", ValidationReason.CI_OIDC_POLICY_TOO_BROAD);
        }
        if (command.allowSync() && rules.stream().noneMatch(OidcClaimRule::isProtected)) {
            throw ValidationException.invalid("allow_sync", ValidationReason.CI_OIDC_SYNC_REQUIRES_PROTECTED);
        }
        String refClaim = validateOptionalClaimName("ref_claim", command.refClaim());
        String commitClaim = validateOptionalClaimName("commit_claim", command.commitClaim());
        return new ValidatedPolicy(projectId, label, issuer, audience, subjectPattern, rules, command.allowSync(),
                command.allowPrivateJwks(), refClaim, commitClaim, command.state());
    }

    private static boolean acceptsEveryValue(OidcClaimRule rule) {
        return rule.match() == OidcClaimMatch.GLOB && GlobMatcher.isWildcardOnly(rule.expected());
    }

    private static String validateHttpsIssuer(@Nullable String raw) {
        String trimmed = requireText("issuer", raw, MAX_ISSUER_LENGTH);
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException bad) {
            throw ValidationException.invalid("issuer", ValidationReason.CI_OIDC_ISSUER_HTTPS, bad);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw ValidationException.invalid("issuer", ValidationReason.CI_OIDC_ISSUER_HTTPS);
        }
        return trimmed;
    }

    private static List<OidcClaimRule> validateClaimRules(@Nullable List<@Nullable OidcClaimRule> input) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        if (input.size() > MAX_CLAIM_RULES) {
            throw ValidationException.invalid("claim_rules", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(MAX_CLAIM_RULES));
        }
        List<OidcClaimRule> out = new ArrayList<>(input.size());
        for (int i = 0; i < input.size(); i++) {
            OidcClaimRule rule = input.get(i);
            String path = "claim_rules[" + i + "]";
            if (rule == null) {
                throw ValidationException.invalid(path, ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
            }
            String claim = VisibleText.token(rule.claim());
            String expected = VisibleText.token(rule.expected());
            if (isNoClaimText(claim, MAX_CLAIM_NAME_LENGTH) || isNoClaimText(expected, MAX_CLAIM_VALUE_LENGTH)
                    || RESERVED_CLAIMS.contains(claim)) {
                throw ValidationException.invalid(path, ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
            }
            if (rule.protectedFlag() == 1 && rule.match() != OidcClaimMatch.EXACT) {
                throw ValidationException.invalid(path, ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
            }
            out.add(new OidcClaimRule(claim, rule.match(), expected, rule.protectedFlag()));
        }
        return List.copyOf(out);
    }

    private static @Nullable String validateOptionalClaimName(String field, @Nullable String raw) {
        String name = VisibleText.token(raw);
        if (name.isEmpty()) {
            return null;
        }
        if (isNoClaimText(name, MAX_CLAIM_NAME_LENGTH) || RESERVED_CLAIMS.contains(name)) {
            throw ValidationException.invalid(field, ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
        }
        return name;
    }

    private static boolean isNoClaimText(String text, int maxLength) {
        return text.isEmpty() || text.length() > maxLength || VisibleText.firstDisallowed(text, false) >= 0;
    }

    /** A value that is compared with a claim of a token: checked as a text field is, and kept in the Unicode form it was given in. */
    private static String requireText(String field, @Nullable String raw, int maxLength) {
        if (VisibleText.isBlank(field, raw)) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        String trimmed = VisibleText.stripEdges(raw);
        if (trimmed.length() > maxLength) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(maxLength));
        }
        return trimmed;
    }

    private PolicyRow requireUnrevoked(@Nullable String policyId) {
        String id = VisibleText.token(policyId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("policy_id", ValidationReason.REQUIRED);
        }
        return trusts.findById(id)
                .filter(policy -> policy.state() != OidcTrustState.REVOKED)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oidc_trust", id)));
    }

    private JsonDocument serializeRules(List<OidcClaimRule> rules) {
        List<StoredClaimRule> stored = rules.stream()
                .map(r -> new StoredClaimRule(r.claim(), r.match().name(), r.expected(), r.protectedFlag()))
                .toList();
        return json.write(stored);
    }

    OidcTrustPolicy toModel(PolicyRow row) {
        StoredClaimRule[] parsed = json.read(row.claimRulesJson(), StoredClaimRule[].class);
        List<OidcClaimRule> rules = new ArrayList<>(parsed.length);
        for (StoredClaimRule r : parsed) {
            rules.add(new OidcClaimRule(r.claim(), OidcClaimMatch.valueOf(r.match()), r.expected(), r.protectedFlag()));
        }
        return new OidcTrustPolicy(row.id(), row.projectId(), row.label(), row.issuer(), row.audience(),
                row.subjectPattern(), List.copyOf(rules), row.allowSyncFlag(), row.allowPrivateJwksFlag(),
                row.refClaim(), row.commitClaim(), row.state(), row.version(), row.createdBy(), row.createdAt(),
                row.updatedBy(), row.updatedAt());
    }

    private String randomPolicyId() {
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return "tp_" + HexFormat.of().formatHex(bytes);
    }
}
