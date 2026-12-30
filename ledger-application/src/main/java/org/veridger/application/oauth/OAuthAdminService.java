// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.admin.AuditDetail;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.Shown;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.FamilyFilter;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthResponseType;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * Dynamic Client Registration (RFC 7591) and owner-driven OAuth 2.1 client and token-family administration.
 *
 * <p>Owner mutations here touch neither {@code project} nor {@code session_grant}, so they acquire
 * {@code Counter.OWNER_AUDIT} first via {@link OwnerAuditWriter#recordFirst} (matching {@code PasskeyService} and
 * {@code AdminSessionService}).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class OAuthAdminService {

    private static final int CLIENT_NAME_MAX = 200;
    /** The most redirect URIs of a dynamic registration, which anybody can send without signing in. */
    private static final int MAX_REDIRECT_URIS = 10;
    private static final int REASON_MAX = 400;
    /** The most rows of one page of a console list. */
    private static final int MAX_PAGE = 100;
    private static final int IMMEDIATE_DCR_PRUNE_BATCH = 500;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    /** The actor of the owner audit row of a dynamic registration, which nobody signs in for (RFC 7591 is anonymous). */
    static final OwnerIdentity DCR_ACTOR = OwnerIdentity.of("dcr:anonymous");

    /** Owner audit actions surfaced on the {@code /oauth} Audit tab. */
    public static final List<OwnerAction> OAUTH_AND_CI_AUDIT_ACTIONS = List.of(
            OwnerAction.OAUTH_CLIENT_ADDED,
            OwnerAction.OAUTH_CLIENT_EDITED,
            OwnerAction.OAUTH_CLIENT_REVOKED,
            OwnerAction.OAUTH_GRANT_ISSUED,
            OwnerAction.OAUTH_GRANT_REVOKED,
            OwnerAction.OAUTH_GRANT_REV_ALL,
            OwnerAction.OAUTH_KEY_RETIRED,
            OwnerAction.OAUTH_KEY_ROTATE,
            OwnerAction.OAUTH_TTL_SET,
            OwnerAction.OAUTH_SETTING_SET,
            OwnerAction.OAUTH_DCR_PRUNED,
            OwnerAction.OAUTH_CONSENT_CLEAR,
            OwnerAction.CI_TOKEN_ISSUE,
            OwnerAction.CI_TOKEN_REVOKE,
            OwnerAction.OIDC_TRUST_SET);

    /** Input of RFC 7591 Dynamic Client Registration ({@code POST /oauth/register}). */
    public record DcrRequest(@Nullable String clientName, @Nullable List<@Nullable String> redirectUris,
            @Nullable List<@Nullable String> grantTypes, @Nullable List<@Nullable String> responseTypes,
            @Nullable String tokenEndpointAuthMethod) {
    }

    /** Outcome of RFC 7591 registration without throwing String-bearing protocol exceptions. */
    public sealed interface DcrOutcome {
        record Registered(RegisteredClient client) implements DcrOutcome {
        }

        record Rejected(OAuthProtocolError error) implements DcrOutcome {
        }
    }

    /** Owner command to register a manual OAuth client via Admin Web or {@code ledger-server-tool}. */
    public record ManualClientCommand(@Nullable String clientName, @Nullable List<@Nullable String> redirectUris,
            @Nullable OAuthClientAuthMethod authMethod) {
    }

    /** Owner command to edit a live manual OAuth client's display name and redirect URIs. */
    public record UpdateManualClientCommand(@Nullable String clientId, @Nullable String clientName,
            @Nullable List<@Nullable String> redirectUris) {
    }

    /** Newly registered client alongside its one-time plaintext {@code clientSecret} (null for public clients). */
    public record RegisteredClient(OAuthClient client, @Nullable String clientSecret) {
    }

    /** Server-side filters for the OAuth connections tab (any null field is ignored). */
    public record ConnectionFilter(boolean liveOnly, @Nullable String clientId, @Nullable String authorId,
            @Nullable String projectId, @Nullable Instant refreshedAfter) {
    }

    /** Keyset page of OAuth and CI owner audit rows. */
    public record AuditPage(List<OwnerAuditEntry> rows, @Nullable Long nextAfterId) {
    }

    private final OAuthClientRepository clients;
    private final OAuthTokenRepository tokens;
    private final LedgerJson json;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final OAuthSettingRepository settings;
    private final OwnerAuditQueryRepository auditQuery;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    /**
     * Registers a client through RFC 7591 Dynamic Client Registration, if fewer than {@code registrationLimit}
     * dynamically registered clients are live (not revoked); otherwise the request is rejected with
     * {@link OAuthProtocolError#TEMPORARILY_UNAVAILABLE} until the retention cleanup removes unused ones or the owner
     * revokes some.
     *
     * <p>The registration is recorded in the owner audit trail ({@code OAUTH_CLIENT_ADDED} by {@code dcr:anonymous}). The
     * audit number is taken first, as for every owner operation without a grant: its lock serializes the registrations,
     * so the count and the insert cannot interleave and the limit holds under concurrent requests. A request over the
     * limit is refused by a count without the lock first, so a flood of registrations at the limit does not queue on that
     * lock.
     *
     * @throws ConflictException CONCURRENT_MODIFICATION when another registration took the last free place between that
     *                           count and the one under the lock; the transaction, with its audit number, is rolled back
     */
    public DcrOutcome registerDynamicClient(@Nullable DcrRequest request, int registrationLimit) {
        return registerDynamicClient(request, registrationLimit, currentDcrRedirectHosts());
    }

    /**
     * Registers a dynamically registered client enforcing the given exact https redirect-host allowlist (empty list
     * allows loopback redirects only) and metadata sanitization rules.
     */
    public DcrOutcome registerDynamicClient(@Nullable DcrRequest request, int registrationLimit,
            @Nullable List<String> allowedHttpsHosts) {
        Optional<OAuthProtocolError> invalid = checkDynamicRequest(request, allowedHttpsHosts);
        if (invalid.isPresent()) {
            return new DcrOutcome.Rejected(invalid.orElseThrow());
        }
        if (clients.countLiveDynamic() >= registrationLimit) {
            OAuthOperationsLog.dcrCapacityReached(registrationLimit);
            return new DcrOutcome.Rejected(OAuthProtocolError.TEMPORARILY_UNAVAILABLE);
        }
        DcrRequest validatedRequest = Objects.requireNonNull(request);
        List<String> redirects = List.copyOf(validatedRedirects(Objects.requireNonNull(validatedRequest.redirectUris())));
        OAuthClientAuthMethod authMethod = dynamicAuthMethod(validatedRequest.tokenEndpointAuthMethod());
        String name = dynamicClientName(validatedRequest.clientName());
        RegisteredClient created = audit.recordFirst(DCR_ACTOR, OwnerAction.OAUTH_CLIENT_ADDED, name, () -> {
            if (clients.countLiveDynamic() >= registrationLimit) {
                OAuthOperationsLog.dcrCapacityReached(registrationLimit);
                throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("oauth_client", "DCR"));
            }
            return persistNewClient(name, redirects, OAuthRegistrationKind.DCR, authMethod, DCR_ACTOR.value());
        }, registered -> "client_id=" + registered.client().clientId() + " registration=DCR auth_method="
                        + authMethod.wireValue() + " redirects=" + redirects.size());
        return new DcrOutcome.Registered(created);
    }

    private List<String> currentDcrRedirectHosts() {
        JsonDocument hostsJson = settings.read().dcrRedirectHostsJson();
        return hostsJson == null ? List.of() : List.of(json.read(hostsJson, String[].class));
    }

    private static Optional<OAuthProtocolError> checkDynamicRequest(@Nullable DcrRequest request,
            @Nullable List<String> allowedHttpsHosts) {
        if (request == null || request.redirectUris() == null || request.redirectUris().isEmpty()
                || request.redirectUris().size() > MAX_REDIRECT_URIS) {
            return Optional.of(OAuthProtocolError.INVALID_REDIRECT_URI);
        }
        for (String uri : request.redirectUris()) {
            if (!OAuthUriPolicy.isAllowedDcrRedirectUri(uri, allowedHttpsHosts)) {
                return Optional.of(OAuthProtocolError.INVALID_REDIRECT_URI);
            }
        }
        if (request.grantTypes() != null && !request.grantTypes().isEmpty()) {
            boolean hasAuthCode = false;
            for (String grant : request.grantTypes()) {
                Optional<OAuthGrantType> resolved = OAuthGrantType.fromWireValue(grant);
                if (resolved.isEmpty()) {
                    return Optional.of(OAuthProtocolError.INVALID_CLIENT_METADATA);
                }
                if (resolved.orElseThrow() == OAuthGrantType.AUTHORIZATION_CODE) {
                    hasAuthCode = true;
                }
            }
            if (!hasAuthCode) {
                return Optional.of(OAuthProtocolError.INVALID_CLIENT_METADATA);
            }
        }
        if (request.responseTypes() != null && !request.responseTypes().isEmpty()
                && (request.responseTypes().size() != 1
                        || OAuthResponseType.fromWireValue(request.responseTypes().getFirst())
                                .filter(type -> type == OAuthResponseType.CODE).isEmpty())) {
            return Optional.of(OAuthProtocolError.INVALID_CLIENT_METADATA);
        }
        String authMethod = VisibleText.token(request.tokenEndpointAuthMethod());
        if (!authMethod.isEmpty() && OAuthClientAuthMethod.fromWireValue(authMethod).isEmpty()) {
            return Optional.of(OAuthProtocolError.INVALID_CLIENT_METADATA);
        }
        if (!OAuthUriPolicy.isValidDcrClientName(request.clientName())) {
            return Optional.of(OAuthProtocolError.INVALID_CLIENT_METADATA);
        }
        return Optional.empty();
    }

    private static Set<String> validatedRedirects(List<@Nullable String> redirectUris) {
        Set<String> validated = new LinkedHashSet<>();
        for (String uri : redirectUris) {
            validated.add(OAuthUriPolicy.validateRedirectUri(uri).orElseThrow());
        }
        return validated;
    }

    private static OAuthClientAuthMethod dynamicAuthMethod(@Nullable String wireValue) {
        String method = VisibleText.token(wireValue);
        return method.isEmpty() ? OAuthClientAuthMethod.NONE : OAuthClientAuthMethod.fromWireValue(method).orElseThrow();
    }

    private static String dynamicClientName(@Nullable String clientName) {
        String name = VisibleText.token(clientName);
        return name.isEmpty() ? "Dynamic MCP Client" : name;
    }

    private static String requiredClientName(@Nullable String raw) {
        String name = VisibleText.text("client_name", raw, false, true, CLIENT_NAME_MAX);
        if (name == null) {
            throw ValidationException.invalid("client_name", ValidationReason.REQUIRED);
        }
        return name;
    }

    /** Registers a client manually on behalf of the authenticated owner and records {@code OAUTH_CLIENT_ADDED}. */
    public RegisteredClient registerManualClient(@Nullable ManualClientCommand command, OwnerIdentity actor) {
        if (command == null) {
            throw ValidationException.invalid("client_name", ValidationReason.REQUIRED);
        }
        String trimmedName = requiredClientName(command.clientName());
        List<String> redirects = OAuthUriPolicy.requireValidManualRedirectUris(command.redirectUris());
        OAuthClientAuthMethod authMethod = command.authMethod() == null
                ? OAuthClientAuthMethod.NONE
                : command.authMethod();

        return audit.recordFirst(actor, OwnerAction.OAUTH_CLIENT_ADDED, trimmedName,
                () -> persistNewClient(trimmedName, redirects, OAuthRegistrationKind.MANUAL, authMethod, actor.value()),
                created -> "client_id=" + created.client().clientId() + " auth_method=" + authMethod.wireValue()
                        + " redirects=" + redirects.size());
    }

    /**
     * Updates the display name and redirect URIs of a live manually registered OAuth client and records
     * {@code OAUTH_CLIENT_EDITED}. Dynamically registered clients, revoked clients, and unknown client IDs are refused, and so is
     * an edit of a client whose name or redirect URIs are no longer those that the page showed ({@code shown}, see
     * {@link #shown(OAuthClient)}).
     *
     * @throws ValidationException VALIDATION_FAILED when input is invalid or the client is dynamically registered
     * @throws LookupException     NOT_FOUND when no live client has that ID
     */
    public OAuthClient updateManualClient(@Nullable UpdateManualClientCommand command, @Nullable String shown,
            OwnerIdentity actor) {
        if (command == null || VisibleText.token(command.clientId()).isEmpty()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        String trimmedId = VisibleText.token(command.clientId());
        String trimmedName = requiredClientName(command.clientName());
        List<String> redirects = OAuthUriPolicy.requireValidManualRedirectUris(command.redirectUris());
        ClientRow existing = clients.findByClientId(trimmedId)
                .filter(row -> row.revokedAt() == null)
                .orElseThrow(() -> noLive("oauth_client", trimmedId));
        if (existing.registrationKind() != OAuthRegistrationKind.MANUAL) {
            throw ValidationException.invalid("client_id", ValidationReason.CANNOT_BE_SAVED, ErrorPhrase.DCR_CLIENT.text());
        }
        JsonDocument redirectsJson = json.write(redirects);
        OAuthClient updated = audit.recordFirst(actor, OwnerAction.OAUTH_CLIENT_EDITED, existing.clientId(), () -> {
            if (!clients.lockLive(existing.clientId())) {
                throw noLive("oauth_client", trimmedId);
            }
            OAuthClient locked = findClient(existing.clientId()).orElseThrow(() -> noLive("oauth_client", trimmedId));
            Shown.require(shown, shown(locked), "oauth_client", trimmedId);
            if (!clients.updateMetadata(existing.clientId(), trimmedName, redirectsJson)) {
                throw noLive("oauth_client", trimmedId);
            }
            return new OAuthClient(
                    existing.clientId(),
                    existing.secretHash(),
                    trimmedName,
                    redirects,
                    existing.registrationKind(),
                    existing.authMethod(),
                    existing.createdAt(),
                    existing.createdBy(),
                    null,
                    null);
        }, saved -> "client_name=" + AuditDetail.quoted(saved.clientName()) + " redirects=" + saved.redirectUris().size());
        OAuthOperationsLog.clientUpdated(updated.clientId(), updated.redirectUris().size(), actor.value());
        return updated;
    }

    /** The {@link Shown} of the values of a client that {@link #updateManualClient} changes. */
    public static String shown(OAuthClient client) {
        return Shown.of(client.clientName(), client.redirectUris());
    }

    /**
     * Revokes an OAuth client and cascades revocation to every live {@code oauth_token_family} issued to it so active
     * access and refresh tokens stop working immediately. As {@code host-key-revoke} does, a client that is revoked already
     * (also one revoked by another owner action between the read and the update) is no live client: the answer is
     * NOT_FOUND, nothing changes and no audit row is written.
     *
     * @throws LookupException NOT_FOUND when no live client has that ID
     */
    public int revokeClient(@Nullable String clientId, OwnerIdentity actor) {
        String trimmedId = VisibleText.token(clientId);
        if (trimmedId.isEmpty()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        ClientRow existing = clients.findByClientId(trimmedId)
                .filter(row -> row.revokedAt() == null)
                .orElseThrow(() -> noLive("oauth_client", trimmedId));
        int cascaded = audit.recordFirst(actor, OwnerAction.OAUTH_CLIENT_REVOKED, existing.clientId(), () -> {
            Instant now = clock.instant();
            if (!clients.revoke(existing.clientId(), now, actor.value())) {
                // the transaction rolls back, so the audit row whose number was taken is not written either
                throw noLive("oauth_client", trimmedId);
            }
            return tokens.revokeLiveFamiliesForClient(existing.clientId(), now, actor.value(),
                    OAuthRevocationReason.CLIENT_REVOKED);
        }, count -> "client_name=" + AuditDetail.quoted(Objects.toString(existing.clientName(), "")) + " cascaded_families=" + count);
        OAuthOperationsLog.clientRevoked(existing.clientId(), cascaded, actor.value());
        return cascaded;
    }

    /**
     * Revokes one OAuth token family immediately on behalf of the owner. A family that is revoked already is no live
     * family: the answer is NOT_FOUND, nothing changes and no audit row is written (the convention of
     * {@code host-key-revoke}).
     *
     * @return the family as it was read before the revocation
     * @throws LookupException NOT_FOUND when no family with that ID is unrevoked
     */
    public OAuthTokenFamily revokeTokenFamily(@Nullable String familyId, OwnerIdentity actor) {
        String trimmedId = VisibleText.token(familyId);
        if (trimmedId.isEmpty()) {
            throw ValidationException.invalid("family_id", ValidationReason.REQUIRED);
        }
        OAuthTokenFamily existing = tokens.findFamily(trimmedId)
                .filter(family -> family.revokedAt() == null)
                .orElseThrow(() -> noLive("oauth_token_family", trimmedId));
        audit.recordFirst(actor, OwnerAction.OAUTH_GRANT_REVOKED, existing.authorId().value() + "|" + existing.clientId(),
                () -> {
                    if (!tokens.revokeFamily(trimmedId, clock.instant(), actor.value(),
                            OAuthRevocationReason.OWNER_REVOKED)) {
                        throw noLive("oauth_token_family", trimmedId);
                    }
                    return trimmedId;
                },
                revoked -> "family_id=" + revoked);
        OAuthOperationsLog.familyRevoked(trimmedId, existing.clientId(), OAuthRevocationReason.OWNER_REVOKED,
                actor.value());
        return existing;
    }

    /** Revokes the selected live token families in canonical lock order and writes one owner audit entry. */
    public int revokeSelectedFamilies(@Nullable List<@Nullable String> familyIds, OwnerIdentity actor) {
        if (familyIds == null || familyIds.isEmpty()) {
            throw ValidationException.invalid("family_ids", ValidationReason.REQUIRED);
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : familyIds) {
            String id = VisibleText.token(raw);
            if (!id.isEmpty()) {
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            throw ValidationException.invalid("family_ids", ValidationReason.REQUIRED);
        }
        List<String> ordered = unique.stream().sorted(OAuthTokenRepository.FAMILY_LOCK_ORDER).toList();
        return audit.recordFirst(actor, OwnerAction.OAUTH_GRANT_REVOKED, "selected:" + ordered.size(), () -> {
            Instant now = clock.instant();
            int revoked = 0;
            for (String id : ordered) {
                if (tokens.revokeFamily(id, now, actor.value(), OAuthRevocationReason.OWNER_REVOKED)) {
                    revoked++;
                    OAuthOperationsLog.familyRevoked(id, "selected", OAuthRevocationReason.OWNER_REVOKED, actor.value());
                }
            }
            return revoked;
        }, count -> "selected=" + ordered.size() + " revoked=" + count);
    }

    /**
     * Revokes every currently live (unrevoked, unexpired) OAuth token family in canonical lock order with a mandatory
     * reason, recording {@link OwnerAction#OAUTH_GRANT_REV_ALL} in {@code owner_audit}. For the owner at the shell of the server.
     */
    public int revokeAllFamilies(@Nullable String reason, OwnerIdentity actor) {
        return revokeAllFamilies(reason, actor, () -> { });
    }

    /**
     * {@link #revokeAllFamilies(String, OwnerIdentity)} for an owner who is not at the shell of the server. {@code reauthentication}
     * runs as the last check before the change: it spends the owner's proof, or throws when there is none, and a request that is
     * refused for its reason keeps the proof.
     */
    public int revokeAllFamilies(@Nullable String reason, OwnerIdentity actor, Runnable reauthentication) {
        String trimmedReason = VisibleText.text("reason", reason, true, true, REASON_MAX);
        if (trimmedReason == null) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        reauthentication.run();
        int revoked = audit.recordFirst(actor, OwnerAction.OAUTH_GRANT_REV_ALL, "all-oauth-grants",
                () -> tokens.revokeAllLiveFamilies(clock.instant(), actor.value(), OAuthRevocationReason.OWNER_REVOKED),
                count -> "revoked=" + count + " reason=" + trimmedReason);
        OAuthOperationsLog.allFamiliesRevoked(revoked, actor.value());
        return revoked;
    }

    /**
     * Immediately deletes dynamically registered clients that have never been issued an authorization code or token
     * family (clearing their pending consents first) and writes {@link OwnerAction#OAUTH_DCR_PRUNED} to
     * {@code owner_audit}.
     */
    public int pruneUnusedDcrNow(OwnerIdentity actor) {
        int deleted = audit.recordFirst(actor, OwnerAction.OAUTH_DCR_PRUNED, "unused-dcr-clients",
                () -> clients.deleteUnusedDynamicImmediate(IMMEDIATE_DCR_PRUNE_BATCH),
                count -> "deleted=" + count);
        OAuthOperationsLog.dcrPruned(deleted, actor.value());
        return deleted;
    }

    @Transactional(readOnly = true)
    public long liveDynamicClientCount() {
        return clients.countLiveDynamic();
    }

    private static LookupException noLive(String kind, String id) {
        return new LookupException(LookupCode.NOT_FOUND, List.of(kind, id));
    }

    @Transactional(readOnly = true)
    public List<OAuthClient> listClients() {
        List<ClientRow> rows = clients.findAllOrdered();
        List<OAuthClient> mapped = new ArrayList<>(rows.size());
        for (ClientRow row : rows) {
            mapped.add(toDomain(row));
        }
        return List.copyOf(mapped);
    }

    @Transactional(readOnly = true)
    public Optional<OAuthClient> findClient(@Nullable String clientId) {
        String id = VisibleText.token(clientId);
        return id.isEmpty() ? Optional.empty() : clients.findByClientId(id).map(this::toDomain);
    }

    @Transactional(readOnly = true)
    public List<OAuthTokenFamily> listFamilies() {
        return tokens.findAllFamiliesOrdered();
    }

    /**
     * A page of the console lists: the rows in the order of their creation (newest first), the place the page after starts
     * after (null on the last page), and the counts of the whole list.
     */
    public record ConsolePage<T>(List<T> rows, @Nullable CreatedPosition next, long total, long live) {
    }

    /** One page of the clients after {@code after} (null: the first); {@code liveOnly} keeps the clients not revoked. */
    @Transactional(readOnly = true)
    public ConsolePage<OAuthClient> clientPage(boolean liveOnly, @Nullable CreatedPosition after, int limit) {
        int bounded = Math.clamp(limit, 1, MAX_PAGE);
        List<ClientRow> fetched = clients.page(liveOnly, CreatedPosition.key(after), bounded + 1);
        boolean more = fetched.size() > bounded;
        List<OAuthClient> rows = (more ? fetched.subList(0, bounded) : fetched).stream().map(this::toDomain).toList();
        OAuthClientRepository.Totals totals = clients.totals();
        CreatedPosition next = more ? new CreatedPosition(rows.getLast().createdAt(), rows.getLast().clientId()) : null;
        return new ConsolePage<>(rows, next, totals.total(), totals.live());
    }

    /**
     * One page of the token families after {@code after} (null: the first); {@code liveOnly} keeps the families that can
     * still be used now (not revoked, not expired, their client not revoked).
     */
    @Transactional(readOnly = true)
    public ConsolePage<OAuthTokenFamily> familyPage(boolean liveOnly, @Nullable CreatedPosition after, int limit) {
        Instant now = clock.instant();
        int bounded = Math.clamp(limit, 1, MAX_PAGE);
        List<OAuthTokenFamily> fetched = tokens.familyPage(liveOnly, now, CreatedPosition.key(after), bounded + 1);
        return familiesOf(fetched, bounded, now);
    }

    /** The page of the first {@code limit} of the families read, which are one more when another page follows. */
    private ConsolePage<OAuthTokenFamily> familiesOf(List<OAuthTokenFamily> fetched, int limit, Instant now) {
        boolean more = fetched.size() > limit;
        List<OAuthTokenFamily> rows = List.copyOf(more ? fetched.subList(0, limit) : fetched);
        OAuthClientRepository.Totals totals = tokens.familyTotals(now);
        CreatedPosition next = more ? new CreatedPosition(rows.getLast().createdAt(), rows.getLast().familyId()) : null;
        return new ConsolePage<>(rows, next, totals.total(), totals.live());
    }

    /** One page of token families matching server-side client, author, active project-grant, and last-refreshed filters. */
    @Transactional(readOnly = true)
    public ConsolePage<OAuthTokenFamily> familyPageFiltered(ConnectionFilter filter, @Nullable CreatedPosition after,
            int limit) {
        Instant now = clock.instant();
        FamilyFilter repoFilter = new FamilyFilter(filter.liveOnly(), filter.clientId(), filter.authorId(),
                filter.projectId(), filter.refreshedAfter());
        int bounded = Math.clamp(limit, 1, MAX_PAGE);
        List<OAuthTokenFamily> fetched = tokens.familyPageFiltered(repoFilter, now, CreatedPosition.key(after),
                bounded + 1);
        return familiesOf(fetched, bounded, now);
    }

    /** How many token families match {@code filter}, over all pages of the list. */
    @Transactional(readOnly = true)
    public long countFamilies(ConnectionFilter filter) {
        return tokens.countFamiliesFiltered(new FamilyFilter(filter.liveOnly(), filter.clientId(), filter.authorId(),
                filter.projectId(), filter.refreshedAfter()), clock.instant());
    }

    /**
     * Keyset page of OAuth and CI {@code owner_audit} entries, newest first; only the entries of the {@code chosen}
     * actions when any is given (of {@link #OAUTH_AND_CI_AUDIT_ACTIONS}), and only those from {@code since} on when that
     * is given.
     */
    @Transactional(readOnly = true)
    public AuditPage auditPage(@Nullable Long afterId, @Nullable List<OwnerAction> chosen, @Nullable Instant since,
            int limit) {
        return auditPage(afterId, chosen, since, null, limit);
    }

    /** The same page, of the entries whose subject or detail holds {@code text} when that is given. */
    @Transactional(readOnly = true)
    public AuditPage auditPage(@Nullable Long afterId, @Nullable List<OwnerAction> chosen, @Nullable Instant since,
            @Nullable String text, int limit) {
        int bounded = Math.clamp(limit, 1, MAX_PAGE);
        List<OwnerAction> actions = chosen == null || chosen.isEmpty() ? OAUTH_AND_CI_AUDIT_ACTIONS
                : OAUTH_AND_CI_AUDIT_ACTIONS.stream().filter(chosen::contains).toList();
        List<OwnerAuditEntry> fetched = text == null ? auditQuery.pageByActions(actions, afterId, since, bounded + 1)
                : auditQuery.pageByActions(actions, afterId, since, text, bounded + 1);
        boolean more = fetched.size() > bounded;
        List<OwnerAuditEntry> rows = List.copyOf(more ? fetched.subList(0, bounded) : fetched);
        Long next = more ? rows.getLast().id() : null;
        return new AuditPage(rows, next);
    }

    /** The clients of the ids, by id (an id that names none is absent). */
    @Transactional(readOnly = true)
    public Map<String, OAuthClient> clientsOf(List<String> clientIds) {
        Map<String, OAuthClient> found = new LinkedHashMap<>();
        clients.findByClientIds(clientIds.stream().distinct().toList())
                .forEach(row -> found.put(row.clientId(), toDomain(row)));
        return found;
    }

    /** For each of the clients, how many of its token families are neither revoked nor expired now (none: absent). */
    @Transactional(readOnly = true)
    public Map<String, Long> liveFamilyCounts(List<String> clientIds) {
        return tokens.countLiveFamiliesByClient(clientIds, clock.instant());
    }

    @Transactional(readOnly = true)
    public List<OAuthTokenFamily> listLiveFamilies() {
        return tokens.findLiveFamilies(clock.instant());
    }

    private RegisteredClient persistNewClient(String name, List<String> redirects, OAuthRegistrationKind kind,
            OAuthClientAuthMethod authMethod, String createdBy) {
        Instant now = clock.instant();
        String clientId = "oc_" + randomToken(18);
        String rawSecret = authMethod == OAuthClientAuthMethod.NONE ? null : "ocs_" + randomToken(32);
        String secretHash = rawSecret == null ? null : Sha256.ofText(rawSecret).hex();
        ClientRow row = new ClientRow(clientId, secretHash, name, json.write(redirects), kind, authMethod, now,
                createdBy, null, null);
        clients.insert(row);
        OAuthOperationsLog.clientRegistered(clientId, kind, authMethod, createdBy);
        return new RegisteredClient(toDomain(row), rawSecret);
    }

    private OAuthClient toDomain(ClientRow row) {
        String[] uris = json.read(row.redirectUrisJson(), String[].class);
        return new OAuthClient(
                row.clientId(),
                row.secretHash(),
                Objects.requireNonNull(row.clientName(), "clientName"),
                List.of(uris),
                row.registrationKind(),
                row.authMethod(),
                row.createdAt(),
                row.createdBy(),
                row.revokedAt(),
                row.revokedBy());
    }

    private String randomToken(int byteLength) {
        byte[] bytes = new byte[byteLength];
        random.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }
}
