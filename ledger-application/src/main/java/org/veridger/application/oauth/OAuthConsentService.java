// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthResponseType;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.Tokens;

/**
 * Validates OAuth 2.1 authorization requests, records owner consent with initial project grants in canonical
 * {@code GrantService} lock order ({@code project -> ledger_session -> session_grant -> SESSION_GRANT ->
 * OAUTH_AUTH_CODE -> OWNER_AUDIT}, and then the live {@code oauth_client} row before the code that refers to it, as the
 * owner's operations on the clients lock it after {@code OWNER_AUDIT}), and executes single-use plaintext-free handoff
 * completion.
 */
@Service
@Transactional
public class OAuthConsentService {

    public static final Duration HANDOFF_TTL = Duration.ofSeconds(60);
    /**
     * The lifetime of an authorization code, fixed at 120 seconds and not configurable: long enough for a client to
     * redeem the code right after the redirect, well under the 10 minutes RFC 6749 section 4.1.2 allows.
     */
    public static final Duration AUTH_CODE_TTL = Duration.ofSeconds(120);
    public static final Duration PENDING_CONSENT_TTL = Duration.ofMinutes(15);
    public static final int MAX_PENDING_CONSENTS_GLOBAL = 256;
    public static final int MAX_PENDING_CONSENTS_PER_CLIENT = 16;

    public static final int MAX_STATE_LENGTH = 4096;
    private static final Pattern PKCE_CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43,128}");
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

    private final OAuthClientRepository clients;
    private final OAuthAuthCodeRepository authCodes;
    private final ProjectRepository projects;
    private final ProjectPinner projectPinner;
    private final LedgerSessionRepository sessions;
    private final SessionGrantRepository sessionGrants;
    private final GrantStateRepository grantState;
    private final IdAllocator ids;
    private final LedgerJson json;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final OAuthPendingConsentRepository pendingConsents;
    private final OAuthSettingRepository settings;
    private final SecureRandom random = new SecureRandom();

    public OAuthConsentService(OAuthClientRepository clients, OAuthAuthCodeRepository authCodes,
            ProjectRepository projects, ProjectPinner projectPinner, LedgerSessionRepository sessions,
            SessionGrantRepository sessionGrants, GrantStateRepository grantState, IdAllocator ids, LedgerJson json,
            OwnerAuditWriter audit, Clock clock, OAuthPendingConsentRepository pendingConsents,
            OAuthSettingRepository settings) {
        this.clients = clients;
        this.authCodes = authCodes;
        this.projects = projects;
        this.projectPinner = projectPinner;
        this.sessions = sessions;
        this.sessionGrants = sessionGrants;
        this.grantState = grantState;
        this.ids = ids;
        this.json = json;
        this.audit = audit;
        this.clock = clock;
        this.pendingConsents = pendingConsents;
        this.settings = settings;
    }

    /**
     * Validates {@code client_id}, exact {@code redirect_uri}, {@code response_type=code}, PKCE {@code S256},
     * RFC 8707 {@code resource}, and {@code scope}. Any failure throws {@link ValidationException} or
     * {@link LookupException} so the caller renders an error screen without redirecting to an untrusted URI.
     */
    @Transactional(readOnly = true)
    public ValidatedAuthorizeRequest validateAuthorizeRequest(@Nullable AuthorizeQuery query) {
        return checkAuthorize(query);
    }

    /** Generates a fresh default {@code oauth:<12-hex>} session identifier for the consent form. */
    public AuthorId suggestDefaultAuthor() {
        byte[] bytes = new byte[6];
        random.nextBytes(bytes);
        return AuthorId.of(AuthorId.OAUTH_PREFIX + HexFormat.of().formatHex(bytes));
    }

    /**
     * Validates an authorization request and atomically creates a short-lived pending consent row bound to
     * {@code actor} and the exact request parameters, enforcing global ({@value #MAX_PENDING_CONSENTS_GLOBAL}) and
     * per-client ({@value #MAX_PENDING_CONSENTS_PER_CLIENT}) live caps serialized via {@link Counter#OAUTH_AUTH_CODE}
     * (canonical lock order before {@code oauth_client} and {@code oauth_pending_consent}).
     */
    public PendingConsentView createPendingConsent(@Nullable AuthorizeQuery query, OwnerIdentity actor) {
        Objects.requireNonNull(actor, "actor");
        ValidatedAuthorizeRequest checked = checkAuthorize(query);
        String clientId = checked.client().clientId();
        Instant now = clock.instant();
        if (pendingConsents.countLive(now) >= MAX_PENDING_CONSENTS_GLOBAL
                || pendingConsents.countLiveByClient(clientId, now) >= MAX_PENDING_CONSENTS_PER_CLIENT) {
            OAuthOperationsLog.pendingConsentCapacityReached(clientId);
            throw ValidationException.invalid("consent", ValidationReason.OAUTH_PAUSED);
        }
        long consentSeq = ids.next(Counter.OAUTH_AUTH_CODE);
        if (pendingConsents.countLive(now) >= MAX_PENDING_CONSENTS_GLOBAL
                || pendingConsents.countLiveByClient(clientId, now) >= MAX_PENDING_CONSENTS_PER_CLIENT) {
            OAuthOperationsLog.pendingConsentCapacityReached(clientId);
            throw ValidationException.invalid("consent", ValidationReason.OAUTH_PAUSED);
        }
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
        ValidatedAuthorizeRequest checked = checkAuthorize(command.query());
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
        ValidatedAuthorizeRequest checked = checkAuthorize(command.query());
        return approveChecked(command, checked, null, actor, clock.instant());
    }

    private ApprovalHandoff approveChecked(ApproveCommand command, ValidatedAuthorizeRequest checked,
            @Nullable String requiredConsentId, OwnerIdentity actor, Instant now) {
        AuthorId author = resolveAuthor(command.requestedAuthor());
        Map<ProjectId, List<Scope>> plannedGrants = planGrants(command.grants());

        // 1. Pin every target project in canonical LockOrder.PROJECT order
        List<ProjectId> orderedProjects = plannedGrants.keySet().stream().sorted(LockOrder.PROJECT).toList();
        for (ProjectId project : orderedProjects) {
            projectPinner.pin(project);
        }

        // 2. Lock latest ledger_session row and ensure an active generation exists
        LedgerSession latest = sessions.lockLatest(author);
        long sessionNo = ensureActiveSession(author, latest, now);

        // 3. Leave every live grant as it is, with its expiry and note, and issue only what is missing. An expired grant that
        // was never revoked still holds the key of the live one: those are closed first, in canonical (LockOrder.PROJECT,
        // LockOrder.SCOPE) order, so that id_counter is never held while acquiring session_grant locks.
        Map<ProjectId, List<Scope>> missing = missingGrants(author, plannedGrants, now);
        String note = command.grantNote() == null || command.grantNote().isBlank()
                ? "OAuth 2.1 consent (" + checked.client().clientName() + ")"
                : command.grantNote().strip();
        for (ProjectId project : orderedProjects) {
            for (Scope scope : missing.get(project)) {
                closeExpiredGrant(author, project, scope, now);
            }
        }
        List<Long> issuedIds = new ArrayList<>();
        for (ProjectId project : orderedProjects) {
            for (Scope scope : missing.get(project)) {
                issuedIds.add(insertGrant(author, project, scope, now, note, sessionNo));
            }
        }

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
        String grantSummary = orderedProjects.stream()
                .filter(p -> !missing.get(p).isEmpty())
                .map(p -> p.value() + ":" + missing.get(p).stream().map(Scope::token).collect(Collectors.joining(",")))
                .collect(Collectors.joining(";"));
        int kept = plannedGrants.values().stream().mapToInt(List::size).sum() - issuedIds.size();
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
        }, ignored -> "client_name=" + checked.client().clientName() + " grants=" + issuedIds.size()
                + (kept == 0 ? "" : " kept=" + kept) + (grantSummary.isEmpty() ? "" : " scopes=" + grantSummary));

        return new ApprovalHandoff(rawHandoff, author, issuedIds.size());
    }

    /**
     * Redeems a single-use {@code handoff} token from {@code GET /oauth/complete} for the matching owner, generates
     * the plaintext authorization {@code code} in memory, stores only {@code code_hash} via conditional UPDATE, and
     * returns the redirect URI.
     */
    public CompletedRedirect completeHandoff(@Nullable String rawHandoff, OwnerIdentity actor) {
        requireOAuthActive();
        if (rawHandoff == null || rawHandoff.isBlank()) {
            throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
        }
        Instant now = clock.instant();
        String handoffHash = Sha256.ofText(rawHandoff.strip()).hex();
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
        ValidatedAuthorizeRequest checked = checkAuthorize(query);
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
        List<String> allowedDcrHosts = requireOAuthActive();
        String redirectUri = query == null ? null : query.redirectUri();
        requireLiveRegisteredClient(query == null ? null : query.clientId(), redirectUri, allowedDcrHosts);
        String state = query.state() == null || query.state().isBlank() ? null : checkedState(query.state());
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
        ValidatedAuthorizeRequest checked = checkAuthorize(query);
        Instant now = clock.instant();
        if (candidateId != null && !candidateId.isBlank()) {
            String trimmed = candidateId.strip();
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
        if (consentId == null || consentId.isBlank()) {
            throw new ConflictException(ConflictCode.OAUTH_CONSENT_CHANGED, List.of("oauth_pending_consent"));
        }
        String trimmed = consentId.strip();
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

    private List<String> requireOAuthActive() {
        OAuthSettingRepository.SettingRow row = settings.read();
        if (row.opState() == OAuthOperationalState.OFF) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth", "disabled"));
        }
        if (row.opState() == OAuthOperationalState.PAUSED) {
            throw ValidationException.invalid("oauth", ValidationReason.OAUTH_PAUSED);
        }
        JsonDocument hostsJson = row.dcrRedirectHostsJson();
        return hostsJson == null ? List.of() : List.of(json.read(hostsJson, String[].class));
    }

    private ValidatedAuthorizeRequest checkAuthorize(@Nullable AuthorizeQuery query) {
        List<String> allowedDcrHosts = requireOAuthActive();
        if (query == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        OAuthClient client = requireLiveRegisteredClient(query.clientId(), query.redirectUri(), allowedDcrHosts);
        if (OAuthResponseType.fromWireValue(query.responseType())
                .filter(type -> type == OAuthResponseType.CODE).isEmpty()) {
            throw ValidationException.invalid("response_type", ValidationReason.UNKNOWN_VALUE,
                    OAuthResponseType.wireValues(), String.valueOf(query.responseType()));
        }
        if (!"S256".equals(query.codeChallengeMethod())) {
            throw ValidationException.invalid("code_challenge_method", ValidationReason.UNKNOWN_VALUE, List.of("S256"),
                    String.valueOf(query.codeChallengeMethod()));
        }
        if (query.codeChallenge() == null || !PKCE_CHALLENGE.matcher(query.codeChallenge()).matches()) {
            throw ValidationException.invalid("code_challenge", ValidationReason.MUST_MATCH,
                    "[A-Za-z0-9_-]{43,128}");
        }
        String state = query.state() == null || query.state().isBlank() ? null : checkedState(query.state());
        String expectedResource = OAuthUriPolicy.canonicalHttpUri(query.expectedResourceUri())
                .orElseThrow(() -> ValidationException.invalid("resource", ValidationReason.REQUIRED));
        String resolvedResource = expectedResource;
        if (query.resource() != null && !query.resource().isBlank()) {
            String requestedResource = OAuthUriPolicy.canonicalHttpUri(query.resource())
                    .orElseThrow(() -> ValidationException.invalid("resource", ValidationReason.UNKNOWN_VALUE,
                            List.of(expectedResource), query.resource()));
            if (!Objects.equals(expectedResource, requestedResource)) {
                throw ValidationException.invalid("resource", ValidationReason.UNKNOWN_VALUE,
                        List.of(expectedResource), query.resource());
            }
            resolvedResource = requestedResource;
        }
        String grantedScopes = OAuthUriPolicy.normalizeScopes(query.scope())
                .orElseThrow(() -> ValidationException.invalid("scope", ValidationReason.UNKNOWN_VALUE,
                        OAuthUriPolicy.SUPPORTED_SCOPES, String.valueOf(query.scope())));
        String redirectUri = Objects.requireNonNull(query.redirectUri());
        return new ValidatedAuthorizeRequest(client, redirectUri, state, query.codeChallenge(),
                resolvedResource, grantedScopes);
    }

    private OAuthClient requireLiveRegisteredClient(@Nullable String clientId, @Nullable String redirectUri,
            List<String> allowedDcrHosts) {
        if (clientId == null || clientId.isBlank()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        ClientRow row = clients.findByClientId(clientId.strip())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", clientId.strip())));
        String[] uris = json.read(row.redirectUrisJson(), String[].class);
        OAuthClient client = new OAuthClient(row.clientId(), row.secretHash(),
                Objects.requireNonNull(row.clientName(), "clientName"), List.of(uris), row.registrationKind(),
                row.authMethod(), row.createdAt(), row.createdBy(), row.revokedAt(), row.revokedBy());
        if (!client.isLive()) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", client.clientId()));
        }
        if (redirectUri == null || redirectUri.isBlank()
                || OAuthUriPolicy.validateRedirectUri(redirectUri).isEmpty()) {
            throw ValidationException.invalid("redirect_uri", ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        }
        if (client.redirectUris().stream().noneMatch(u -> OAuthUriPolicy.redirectUriMatches(u, redirectUri))) {
            throw ValidationException.invalid("redirect_uri", ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED);
        }
        if (client.registrationKind() == OAuthRegistrationKind.DCR
                && !OAuthUriPolicy.isAllowedDcrRedirectUri(redirectUri, allowedDcrHosts)) {
            throw ValidationException.invalid("redirect_uri", ValidationReason.OAUTH_DCR_HOST_NOT_ALLOWED);
        }
        return client;
    }

    private static String checkedState(String state) {
        if (state.length() > MAX_STATE_LENGTH) {
            throw ValidationException.invalid("state", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_STATE_LENGTH));
        }
        return state;
    }

    private AuthorId resolveAuthor(@Nullable String requestedAuthor) {
        if (requestedAuthor == null || requestedAuthor.isBlank()) {
            return suggestDefaultAuthor();
        }
        String trimmed = requestedAuthor.strip();
        if (!AuthorId.isSessionId(trimmed)) {
            throw new TrustException(TrustCode.AUTHOR_ID_FORMAT, List.of(trimmed));
        }
        if (!AuthorId.isOAuthSessionId(trimmed)) {
            throw ValidationException.invalid("author", ValidationReason.MUST_START_WITH, AuthorId.OAUTH_PREFIX);
        }
        return AuthorId.of(trimmed);
    }

    private Map<ProjectId, List<Scope>> planGrants(@Nullable List<@Nullable ProjectGrantSelection> selections) {
        if (selections == null || selections.isEmpty()) {
            return Map.of();
        }
        Map<ProjectId, Set<Scope>> byProject = new LinkedHashMap<>();
        for (ProjectGrantSelection selection : selections) {
            if (selection == null || selection.project() == null || selection.project().isBlank()
                    || selection.scopes() == null || selection.scopes().isEmpty()) {
                continue;
            }
            ProjectId projectId = ProjectId.of(selection.project().strip());
            if (!projects.existsById(projectId)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("project", projectId.value()));
            }
            Set<Scope> scopes = byProject.computeIfAbsent(projectId, ignored -> new LinkedHashSet<>());
            for (String token : selection.scopes()) {
                if (token != null && !token.isBlank()) {
                    scopes.add(Tokens.parse("scopes", token.strip(), Scope.values()));
                }
            }
        }
        Map<ProjectId, List<Scope>> planned = new LinkedHashMap<>();
        byProject.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .sorted(Map.Entry.comparingByKey(LockOrder.PROJECT))
                .forEach(entry -> planned.put(entry.getKey(), List.copyOf(entry.getValue())));
        return planned;
    }

    private long ensureActiveSession(AuthorId author, @Nullable LedgerSession latest, Instant now) {
        if (latest != null && latest.enabled()) {
            return latest.number();
        }
        long number = latest == null ? 1L : latest.number() + 1L;
        try {
            sessions.insert(author, number, latest == null ? null : latest.alias(), true, latest == null ? null : now);
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("session " + author.value()), duplicate);
        }
        return number;
    }

    /** What {@code planned} asks for and {@code author} holds no live grant of, by project, in the order of the locks. */
    private Map<ProjectId, List<Scope>> missingGrants(AuthorId author, Map<ProjectId, List<Scope>> planned, Instant now) {
        Map<ProjectId, List<Scope>> missing = new LinkedHashMap<>();
        planned.forEach((project, scopes) -> {
            Set<Scope> live = grantState.findLive(author, project, now).stream().map(SessionGrant::scope)
                    .collect(Collectors.toSet());
            missing.put(project, scopes.stream().filter(scope -> !live.contains(scope)).sorted(LockOrder.SCOPE).toList());
        });
        return missing;
    }

    private void closeExpiredGrant(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        sessionGrants.findByActiveKey(activeKey)
                .ifPresent(open -> grantState.revoke(open.id(), now));
    }

    private long insertGrant(AuthorId author, ProjectId project, Scope scope, Instant now, String note,
            long sessionNo) {
        long id = ids.next(Counter.SESSION_GRANT);
        try {
            sessionGrants.insert(SessionGrant.issue(id, author, project, scope, AuthorId.OWNER, now, null, note,
                    sessionNo));
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY,
                    List.of("grant " + author.value() + "|" + project.value() + "|" + scope.token()), duplicate);
        }
        return id;
    }

    private static String appendParams(String redirectUri, String key, String value, @Nullable String state) {
        StringBuilder target = new StringBuilder(redirectUri);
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
