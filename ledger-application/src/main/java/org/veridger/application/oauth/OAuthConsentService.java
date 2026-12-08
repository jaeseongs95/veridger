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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OAuthResponseType;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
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

    public static final int MAX_STATE_LENGTH = 4096;
    private static final Pattern PKCE_CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43,128}");
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Raw query parameters received on {@code /oauth/authorize}. */
    public record AuthorizeQuery(String clientId, String redirectUri, String responseType, String state,
            String codeChallenge, String codeChallengeMethod, String resource, String scope,
            String expectedResourceUri) {
    }

    /** Verified OAuth 2.1 authorization request ready for entry or owner consent rendering. */
    public record ValidatedAuthorizeRequest(OAuthClient client, String redirectUri, String state, String codeChallenge,
            String resourceUri, String grantedScopes) {
    }

    /** Desired scopes on one project selected on the owner consent screen. */
    public record ProjectGrantSelection(String project, List<String> scopes) {
    }

    /** Owner approval command submitted from {@code POST /oauth/authorize/consent}. */
    public record ApproveCommand(AuthorizeQuery query, String requestedAuthor, List<ProjectGrantSelection> grants,
            String grantNote) {
    }

    /** Result of consent approval containing the one-time raw handoff token for {@code GET /oauth/complete}. */
    public record ApprovalHandoff(String rawHandoff, AuthorId authorId, int issuedGrants) {
    }

    /** Redirect location produced by {@code GET /oauth/complete} or owner denial. */
    public record CompletedRedirect(String locationUri) {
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
    private final SecureRandom random = new SecureRandom();

    public OAuthConsentService(OAuthClientRepository clients, OAuthAuthCodeRepository authCodes,
            ProjectRepository projects, ProjectPinner projectPinner, LedgerSessionRepository sessions,
            SessionGrantRepository sessionGrants, GrantStateRepository grantState, IdAllocator ids, LedgerJson json,
            OwnerAuditWriter audit, Clock clock) {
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
    }

    /**
     * Validates {@code client_id}, exact {@code redirect_uri}, {@code response_type=code}, PKCE {@code S256},
     * RFC 8707 {@code resource}, and {@code scope}. Any failure throws {@link ValidationException} or
     * {@link LookupException} so the caller renders an error screen without redirecting to an untrusted URI.
     */
    @Transactional(readOnly = true)
    public ValidatedAuthorizeRequest validateAuthorizeRequest(AuthorizeQuery query) {
        return checkAuthorize(query);
    }

    /** Generates a fresh default {@code oauth:<12-hex>} session identifier for the consent form. */
    public AuthorId suggestDefaultAuthor() {
        byte[] bytes = new byte[6];
        random.nextBytes(bytes);
        return AuthorId.of(AuthorId.OAUTH_PREFIX + HexFormat.of().formatHex(bytes));
    }

    /**
     * Approves an OAuth 2.1 authorization request, opens/reuses the {@code ledger_session}, issues any selected
     * initial project grants in canonical lock order, stores only {@code handoff_hash} in {@code oauth_auth_code}, and
     * writes {@code OAUTH_GRANT_ISSUED} as the last counter allocation of the transaction.
     *
     * @throws LookupException NOT_FOUND {@code oauth_client} when the client is no longer live once its row is locked
     *                         (revoked, or removed by the retention cleanup, after the request was checked); nothing is
     *                         written
     */
    public ApprovalHandoff approve(ApproveCommand command, OwnerIdentity actor) {
        if (command == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        ValidatedAuthorizeRequest checked = checkAuthorize(command.query());
        AuthorId author = resolveAuthor(command.requestedAuthor());
        Map<ProjectId, List<Scope>> plannedGrants = planGrants(command.grants());
        Instant now = clock.instant();

        // 1. Pin every target project in canonical LockOrder.PROJECT order
        List<ProjectId> orderedProjects = plannedGrants.keySet().stream().sorted(LockOrder.PROJECT).toList();
        for (ProjectId project : orderedProjects) {
            projectPinner.pin(project);
        }

        // 2. Lock latest ledger_session row and ensure an active generation exists
        LedgerSession latest = sessions.lockLatest(author);
        long sessionNo = ensureActiveSession(author, latest, now);

        // 3. Close all existing live grants in canonical (LockOrder.PROJECT, LockOrder.SCOPE) order first, then
        // allocate Counter.SESSION_GRANT and insert new grants so id_counter is never held while acquiring session_grant locks.
        String note = command.grantNote() == null || command.grantNote().isBlank()
                ? "OAuth 2.1 consent (" + checked.client().clientName() + ")"
                : command.grantNote().strip();
        for (ProjectId project : orderedProjects) {
            for (Scope scope : plannedGrants.get(project).stream().sorted(LockOrder.SCOPE).toList()) {
                closeLiveGrant(author, project, scope, now);
            }
        }
        List<Long> issuedIds = new ArrayList<>();
        for (ProjectId project : orderedProjects) {
            for (Scope scope : plannedGrants.get(project).stream().sorted(LockOrder.SCOPE).toList()) {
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

        // 5. LAST counter lock: OwnerAuditWriter (Counter.OWNER_AUDIT), then the live client row, then the code that
        // refers to it: a cleanup that deletes the client either commits first (the client is not live any more and the
        // consent is refused) or waits for this transaction and then sees the code
        String grantSummary = orderedProjects.stream()
                .map(p -> p.value() + ":" + plannedGrants.get(p).stream().map(Scope::token)
                        .collect(Collectors.joining(",")))
                .collect(Collectors.joining(";"));
        String clientId = checked.client().clientId();
        audit.recordFirst(actor, OwnerAction.OAUTH_GRANT_ISSUED, author.value() + "|" + clientId, () -> {
            if (!clients.lockLive(clientId)) {
                throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", clientId));
            }
            authCodes.insertHandoff(handoffRow);
            return handoffRow.id();
        }, ignored -> "client_name=" + checked.client().clientName() + " grants=" + issuedIds.size()
                + (grantSummary.isEmpty() ? "" : " scopes=" + grantSummary));

        return new ApprovalHandoff(rawHandoff, author, issuedIds.size());
    }

    /**
     * Redeems a single-use {@code handoff} token from {@code GET /oauth/complete} for the matching owner, generates
     * the plaintext authorization {@code code} in memory, stores only {@code code_hash} via conditional UPDATE, and
     * returns the redirect URI.
     */
    public CompletedRedirect completeHandoff(String rawHandoff, OwnerIdentity actor) {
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
     * Validates {@code client_id} and {@code redirect_uri} against {@code oauth_client} before building an
     * {@code error=access_denied} redirect so an unverified URI is never redirected to.
     */
    @Transactional(readOnly = true)
    public CompletedRedirect deny(AuthorizeQuery query) {
        OAuthClient client = requireLiveRegisteredClient(query == null ? null : query.clientId(),
                query == null ? null : query.redirectUri());
        String state = query.state() == null || query.state().isBlank() ? null : checkedState(query.state());
        // requireLiveRegisteredClient matched the requested URI against a registered one (a loopback IP literal may
        // differ in its port only), so the answer goes to the URI of the request as RFC 6749 section 4.1.2.1 requires
        return new CompletedRedirect(appendParams(query.redirectUri(), "error", "access_denied", state));
    }

    private ValidatedAuthorizeRequest checkAuthorize(AuthorizeQuery query) {
        if (query == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        OAuthClient client = requireLiveRegisteredClient(query.clientId(), query.redirectUri());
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
        return new ValidatedAuthorizeRequest(client, query.redirectUri(), state, query.codeChallenge(),
                resolvedResource, grantedScopes);
    }

    private OAuthClient requireLiveRegisteredClient(String clientId, String redirectUri) {
        if (clientId == null || clientId.isBlank()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        ClientRow row = clients.findByClientId(clientId.strip())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", clientId.strip())));
        String[] uris = json.read(row.redirectUrisJson(), String[].class);
        OAuthClient client = new OAuthClient(row.clientId(), row.secretHash(), row.clientName(), List.of(uris),
                row.registrationKind(), row.authMethod(), row.createdAt(), row.createdBy(), row.revokedAt(),
                row.revokedBy());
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
        return client;
    }

    private static String checkedState(String state) {
        if (state.length() > MAX_STATE_LENGTH) {
            throw ValidationException.invalid("state", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_STATE_LENGTH));
        }
        return state;
    }

    private AuthorId resolveAuthor(String requestedAuthor) {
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

    private Map<ProjectId, List<Scope>> planGrants(List<ProjectGrantSelection> selections) {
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
                .sorted(Comparator.comparing(Map.Entry::getKey, LockOrder.PROJECT))
                .forEach(entry -> planned.put(entry.getKey(), List.copyOf(entry.getValue())));
        return planned;
    }

    private long ensureActiveSession(AuthorId author, LedgerSession latest, Instant now) {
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

    private void closeLiveGrant(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        sessionGrants.findByActiveKey(activeKey)
                .filter(open -> Objects.equals(activeKey, open.activeKey()))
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

    private static String appendParams(String redirectUri, String key, String value, String state) {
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
