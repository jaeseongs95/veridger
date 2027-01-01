// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.admin.AuditDetail;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.HeaderAddress;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * Validates OAuth 2.1 authorization requests, records owner consent with initial project grants in canonical
 * {@code GrantService} lock order ({@code project -> ledger_session -> session_grant -> SESSION_GRANT ->
 * OAUTH_AUTH_CODE -> OWNER_AUDIT}, and then the live {@code oauth_client} row before the code that refers to it, as the
 * owner's operations on the clients lock it after {@code OWNER_AUDIT}), and executes single-use plaintext-free handoff
 * completion.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class OAuthConsentService {

    public static final Duration HANDOFF_TTL = Duration.ofSeconds(60);
    /**
     * The lifetime of an authorization code, fixed at 120 seconds and not configurable: long enough for a client to
     * redeem the code right after the redirect, well under the 10 minutes RFC 6749 section 4.1.2 allows.
     */
    public static final Duration AUTH_CODE_TTL = Duration.ofSeconds(120);
    public static final Duration PENDING_CONSENT_TTL = Duration.ofMinutes(15);

    public static final int MAX_STATE_LENGTH = 4096;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Raw query parameters received on {@code /oauth/authorize}. */
    public record AuthorizeQuery(@Nullable String clientId, @Nullable String redirectUri, @Nullable String responseType,
            @Nullable String state, @Nullable String codeChallenge, @Nullable String codeChallengeMethod,
            @Nullable String resource, @Nullable String scope, @Nullable String expectedResourceUri) {
    }

    /** Verified OAuth 2.1 authorization request ready for entry or owner consent rendering. */
    public record ValidatedAuthorizeRequest(OAuthClient client, String redirectUri, @Nullable String state,
            String codeChallenge, String resourceUri, String grantedScopes) {
    }

    /** Desired scopes on one project selected on the owner consent screen. */
    public record ProjectGrantSelection(@Nullable String project, @Nullable List<@Nullable String> scopes) {
    }

    /** Owner approval command submitted from {@code POST /oauth/authorize/consent}. */
    public record ApproveCommand(@Nullable AuthorizeQuery query, @Nullable String requestedAuthor,
            @Nullable List<@Nullable ProjectGrantSelection> grants, @Nullable String grantNote) {
    }

    /** Result of consent approval containing the one-time raw handoff token for {@code GET /oauth/complete}. */
    public record ApprovalHandoff(String rawHandoff, AuthorId authorId, int issuedGrants) {
    }

    /** Redirect location produced by {@code GET /oauth/complete} or owner denial. */
    public record CompletedRedirect(String locationUri) {
    }

    /** Pending consent identifier paired with the validated authorization request it binds. */
    public record PendingConsentView(String consentId, ValidatedAuthorizeRequest request) {
    }

    private final AuthorizeRequests requests;
    private final ConsentGrants grants;
    private final OAuthClientRepository clients;
    private final OAuthAuthCodeRepository authCodes;
    private final IdAllocator ids;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final OAuthPendingConsentRepository pendingConsents;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    /**
     * Validates {@code client_id}, exact {@code redirect_uri}, {@code response_type=code}, PKCE {@code S256},
     * RFC 8707 {@code resource}, and {@code scope}. Any failure throws {@link ValidationException} or
     * {@link LookupException} so the caller renders an error screen without redirecting to an untrusted URI.
     */
    @Transactional(readOnly = true)
    public ValidatedAuthorizeRequest validateAuthorizeRequest(@Nullable AuthorizeQuery query) {
        return requests.check(query);
    }

    /** Generates a fresh default {@code oauth:<12-hex>} session identifier for the consent form. */
    // reads nothing of the database, so it opens no transaction of its own
    @Transactional(propagation = Propagation.SUPPORTS)
    public AuthorId suggestDefaultAuthor() {
        byte[] bytes = new byte[6];
        random.nextBytes(bytes);
        return AuthorId.of(AuthorId.OAUTH_PREFIX + HexFormat.of().formatHex(bytes));
    }

    /**
     * Validates an authorization request and atomically creates a short-lived pending consent row bound to
     * {@code actor} and the exact request parameters. The number of the row ({@link Counter#OAUTH_AUTH_CODE}) is taken
     * before {@code oauth_client} and {@code oauth_pending_consent}, the canonical lock order.
     */
    public PendingConsentView createPendingConsent(@Nullable AuthorizeQuery query, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor");
        ValidatedAuthorizeRequest checked = requests.check(query);
        String clientId = checked.client().clientId();
        Instant now = clock.instant();
        long consentSeq = ids.next(Counter.OAUTH_AUTH_CODE);
        if (!clients.lockLive(clientId)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", clientId));
        }
        String consentId = "ocn_" + consentSeq + "_" + randomUrlToken(24);
        OAuthPendingConsent row = new OAuthPendingConsent(
                consentId,
                clientId,
                actor.value(),
                checked.redirectUri(),
                checked.state(),
                checked.codeChallenge(),
                checked.resourceUri(),
                checked.grantedScopes(),
                now,
                now.plus(PENDING_CONSENT_TTL),
                null);
        pendingConsents.insert(row);
        return new PendingConsentView(consentId, checked);
    }

    /**
     * Approves an OAuth 2.1 authorization request bound to a live {@code consentId} produced by
     * {@link #createPendingConsent}. Any missing, expired, already-consumed, or mismatched {@code consentId} is refused
     * with {@link ConflictCode#OAUTH_CONSENT_CHANGED} (HTTP 409) without consuming any pending consent.
     */
    public ApprovalHandoff approveWithConsent(@Nullable ApproveCommand command, @Nullable String consentId,
            OwnerIdentity actor) {
        if (command == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        ValidatedAuthorizeRequest checked = requests.check(command.query());
        Instant now = clock.instant();
        String trimmedConsentId = verifyPendingConsentMatches(consentId, checked, actor, now);
        return approveChecked(command, checked, trimmedConsentId, actor, now);
    }

    /**
     * Approves an OAuth 2.1 authorization request, opens/reuses the {@code ledger_session}, issues the selected
     * project grants that the author does not hold yet in canonical lock order (a live grant stays as it is), stores only
     * {@code handoff_hash} in {@code oauth_auth_code}, and writes {@code OAUTH_GRANT_ISSUED} as the last counter
     * allocation of the transaction.
     *
     * @throws LookupException NOT_FOUND {@code oauth_client} when the client is no longer live once its row is locked
     *                         (revoked, or removed by the retention cleanup, after the request was checked); nothing is
     *                         written
     */
    public ApprovalHandoff approve(@Nullable ApproveCommand command, OwnerIdentity actor) {
        if (command == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        ValidatedAuthorizeRequest checked = requests.check(command.query());
        return approveChecked(command, checked, null, actor, clock.instant());
    }

    private ApprovalHandoff approveChecked(ApproveCommand command, ValidatedAuthorizeRequest checked,
            @Nullable String requiredConsentId, OwnerIdentity actor, Instant now) {
        AuthorId author = resolveAuthor(command.requestedAuthor());
        Map<ProjectId, List<Scope>> plannedGrants = grants.plan(command.grants());

        // 1.-3. the locks of the projects and of the session, then the grants that the author does not hold yet
        String note = Objects.requireNonNullElseGet(TextRule.GRANT_NOTE.optional(command.grantNote()),
                () -> "OAuth 2.1 consent (" + checked.client().clientName() + ")");
        ConsentGrants.Issued issued = grants.issue(author, plannedGrants, note, now);

        // 4. Allocate Counter.OAUTH_AUTH_CODE and persist handoff_hash only (code_hash stays NULL)
        long authCodeId = ids.next(Counter.OAUTH_AUTH_CODE);
        String rawHandoff = randomUrlToken(32);
        String handoffHash = Sha256.ofText(rawHandoff).hex();
        OAuthAuthCode handoffRow = new OAuthAuthCode(
                authCodeId,
                handoffHash,
                null,
                checked.client().clientId(),
                author,
                actor.value(),
                checked.redirectUri(),
                checked.state(),
                checked.codeChallenge(),
                checked.resourceUri(),
                checked.grantedScopes(),
                now,
                now.plus(HANDOFF_TTL),
                null,
                now.plus(AUTH_CODE_TTL),
                null,
                null);

        // 5. LAST counter lock: OwnerAuditWriter (Counter.OWNER_AUDIT), then the live client row, then consume pending
        // consent (if required) and insert the code that refers to the client
        String grantSummary = issued.missing().entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .map(e -> e.getKey().value() + ":" + e.getValue().stream().map(Scope::token).collect(Collectors.joining(",")))
                .collect(Collectors.joining(";"));
        int kept = plannedGrants.values().stream().mapToInt(List::size).sum() - issued.count();
        String clientId = checked.client().clientId();
        audit.recordFirst(actor, OwnerAction.OAUTH_GRANT_ISSUED, author.value() + "|" + clientId, () -> {
            if (!clients.lockLive(clientId)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", clientId));
            }
            if (requiredConsentId != null && !pendingConsents.consume(requiredConsentId, actor.value(), now)) {
                throw new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED, List.of("oauth_pending_consent"));
            }
            authCodes.insertHandoff(handoffRow);
            return handoffRow.id();
        }, ignored -> "client_name=" + AuditDetail.quoted(checked.client().clientName()) + " grants=" + issued.count()
                + (kept == 0 ? "" : " kept=" + kept) + (grantSummary.isEmpty() ? "" : " scopes=" + grantSummary));

        return new ApprovalHandoff(rawHandoff, author, issued.count());
    }

    /**
     * Redeems a single-use {@code handoff} token from {@code GET /oauth/complete} for the matching owner, generates
     * the plaintext authorization {@code code} in memory, stores only {@code code_hash} via conditional UPDATE, and
     * returns the redirect URI.
     */
    public CompletedRedirect completeHandoff(@Nullable String rawHandoff, OwnerIdentity actor) {
        requests.requireActive();
        String handoff = VisibleText.token(rawHandoff);
        if (handoff.isEmpty()) {
            throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
        }
        Instant now = clock.instant();
        String handoffHash = Sha256.ofText(handoff).hex();
        String rawCode = randomUrlToken(32);
        String codeHash = Sha256.ofText(rawCode).hex();
        if (!authCodes.issueCodeForHandoff(handoffHash, actor.value(), codeHash, now)) {
            throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
        }
        OAuthAuthCode row = authCodes.findByHandoffHash(handoffHash)
                .orElseThrow(() -> ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID));
        return new CompletedRedirect(appendParams(row.redirectUri(), "code", rawCode, row.clientState()));
    }

    /**
     * Denies a consent request bound to a live {@code consentId}, atomically consuming that pending consent row and
     * refusing mismatches with {@link ConflictCode#OAUTH_CONSENT_CHANGED} (HTTP 409) without consuming any row.
     */
    public CompletedRedirect denyWithConsent(@Nullable AuthorizeQuery query, @Nullable String consentId,
            OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor");
        ValidatedAuthorizeRequest checked = requests.check(query);
        Instant now = clock.instant();
        String trimmedConsentId = verifyPendingConsentMatches(consentId, checked, actor, now);
        if (!clients.lockLive(checked.client().clientId())) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", checked.client().clientId()));
        }
        if (!pendingConsents.consume(trimmedConsentId, actor.value(), now)) {
            throw new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED, List.of("oauth_pending_consent"));
        }
        return new CompletedRedirect(appendParams(checked.redirectUri(), "error", "access_denied", checked.state()));
    }

    /**
     * Validates {@code client_id} and {@code redirect_uri} against {@code oauth_client} before building an
     * {@code error=access_denied} redirect so an unverified URI is never redirected to.
     */
    @Transactional(readOnly = true)
    public CompletedRedirect deny(@Nullable AuthorizeQuery query) {
        List<String> allowedDcrHosts = requests.requireActive();
        if (query == null) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        String redirectUri = query.redirectUri();
        requests.requireLiveRegisteredClient(query.clientId(), redirectUri, allowedDcrHosts);
        String state = AuthorizeRequests.checkedState(query.state());
        // requireLiveRegisteredClient matched the requested URI against a registered one (a loopback IP literal may
        // differ in its port only), so the answer goes to the URI of the request as RFC 6749 section 4.1.2.1 requires
        return new CompletedRedirect(appendParams(Objects.requireNonNull(redirectUri), "error", "access_denied", state));
    }

    /** Clears all unconsumed pending OAuth consent rows and records {@link OwnerAction#OAUTH_CONSENT_CLEAR}. */
    public int clearPendingConsents(OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor");
        int cleared = audit.recordFirst(actor, OwnerAction.OAUTH_CONSENT_CLEAR, "oauth-pending-consent",
                pendingConsents::clearUnconsumed,
                count -> "cleared=" + count);
        OAuthOperationsLog.pendingConsentsCleared(cleared, actor.value());
        return cleared;
    }

    @Transactional(readOnly = true)
    public long countLivePendingConsents() {
        return pendingConsents.countLive(clock.instant());
    }

    /**
     * Returns {@code candidateId} when it still names a live pending consent matching {@code query} and {@code actor};
     * otherwise creates a fresh pending consent so an HTML recovery screen after 409 renders a submittable form.
     */
    public String ensureLiveConsentId(@Nullable AuthorizeQuery query, @Nullable String candidateId,
            OwnerIdentity actor) {
        ValidatedAuthorizeRequest checked = requests.check(query);
        Instant now = clock.instant();
        String trimmed = VisibleText.token(candidateId);
        if (!trimmed.isEmpty()) {
            boolean stillLive = pendingConsents.findByConsentId(trimmed)
                    .filter(row -> row.isLive(now))
                    .filter(row -> isOfRequest(row, checked, actor))
                    .isPresent();
            if (stillLive) {
                return trimmed;
            }
        }
        return createPendingConsent(query, actor).consentId();
    }

    private String verifyPendingConsentMatches(@Nullable String consentId, ValidatedAuthorizeRequest checked,
            OwnerIdentity actor, Instant now) {
        String trimmed = VisibleText.token(consentId);
        if (trimmed.isEmpty()) {
            throw new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED, List.of("oauth_pending_consent"));
        }
        OAuthPendingConsent pending = pendingConsents.findByConsentId(trimmed)
                .filter(row -> row.isLive(now))
                .orElseThrow(() -> new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED,
                        List.of("oauth_pending_consent")));
        if (!isOfRequest(pending, checked, actor)) {
            throw new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED, List.of("oauth_pending_consent"));
        }
        return trimmed;
    }

    /** Whether the consent was made by this owner for exactly this request. */
    private static boolean isOfRequest(OAuthPendingConsent pending, ValidatedAuthorizeRequest checked, OwnerIdentity actor) {
        return Objects.equals(actor.value(), pending.ownerIdentity())
                && Objects.equals(checked.client().clientId(), pending.clientId())
                && Objects.equals(checked.redirectUri(), pending.redirectUri())
                && Objects.equals(checked.state(), pending.clientState())
                && Objects.equals(checked.codeChallenge(), pending.codeChallenge())
                && Objects.equals(checked.resourceUri(), pending.resourceUri())
                && Objects.equals(checked.grantedScopes(), pending.grantedScopes());
    }

    private AuthorId resolveAuthor(@Nullable String requestedAuthor) {
        String trimmed = VisibleText.token(requestedAuthor);
        if (trimmed.isEmpty()) {
            return suggestDefaultAuthor();
        }
        if (!AuthorId.isSessionId(trimmed)) {
            throw new TrustException(TrustCode.AUTHOR_ID_FORMAT, List.of(trimmed));
        }
        if (!AuthorId.isOAuthSessionId(trimmed)) {
            throw ValidationException.invalid("author", ValidationReason.MUST_START_WITH, AuthorId.OAUTH_PREFIX);
        }
        return AuthorId.of(trimmed);
    }

    private static String appendParams(String redirectUri, String key, String value, @Nullable String state) {
        // the stored URI stays as registered; only what goes into the Location header is encoded
        StringBuilder target = new StringBuilder(HeaderAddress.ascii(redirectUri));
        target.append(redirectUri.contains("?") ? '&' : '?');
        target.append(URLEncoder.encode(key, StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        if (state != null && !state.isEmpty()) {
            target.append("&state=").append(URLEncoder.encode(state, StandardCharsets.UTF_8));
        }
        return target.toString();
    }

    private String randomUrlToken(int byteLength) {
        byte[] bytes = new byte[byteLength];
        random.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }
}
