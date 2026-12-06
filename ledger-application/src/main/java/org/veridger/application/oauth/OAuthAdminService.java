// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;

/**
 * Dynamic Client Registration (RFC 7591) and owner-driven OAuth 2.1 client and token-family administration.
 *
 * <p>Owner mutations here touch neither {@code project} nor {@code session_grant}, so they acquire
 * {@code Counter.OWNER_AUDIT} first via {@link OwnerAuditWriter#recordFirst} (matching {@code PasskeyService} and
 * {@code AdminSessionService}).
 */
@Service
@Transactional
public class OAuthAdminService {

    private static final int CLIENT_NAME_MAX = 200;
    private static final int MAX_REDIRECT_URIS = 10;
    private static final Set<String> SUPPORTED_GRANT_TYPES = Set.of("authorization_code", "refresh_token");
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Input of RFC 7591 Dynamic Client Registration ({@code POST /oauth/register}). */
    public record DcrRequest(String clientName, List<String> redirectUris, List<String> grantTypes,
            List<String> responseTypes, String tokenEndpointAuthMethod) {
    }

    /** Outcome of RFC 7591 registration without throwing String-bearing protocol exceptions. */
    public sealed interface DcrOutcome {
        record Registered(RegisteredClient client) implements DcrOutcome {
        }

        record Rejected(OAuthProtocolError error) implements DcrOutcome {
        }
    }

    /** Owner command to register a manual OAuth client via Admin Web or {@code ledger-cli}. */
    public record ManualClientCommand(String clientName, List<String> redirectUris, OAuthClientAuthMethod authMethod) {
    }

    /** Newly registered client alongside its one-time plaintext {@code clientSecret} (null for public clients). */
    public record RegisteredClient(OAuthClient client, String clientSecret) {
    }

    private final OAuthClientRepository clients;
    private final OAuthTokenRepository tokens;
    private final LedgerJson json;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public OAuthAdminService(OAuthClientRepository clients, OAuthTokenRepository tokens, LedgerJson json,
            OwnerAuditWriter audit, Clock clock) {
        this.clients = clients;
        this.tokens = tokens;
        this.json = json;
        this.audit = audit;
        this.clock = clock;
    }

    /** Registers a client through RFC 7591 Dynamic Client Registration. */
    public DcrOutcome registerDynamicClient(DcrRequest request) {
        if (request == null || request.redirectUris() == null || request.redirectUris().isEmpty()
                || request.redirectUris().size() > MAX_REDIRECT_URIS) {
            return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_REDIRECT_URI);
        }
        Set<String> validatedRedirects = new LinkedHashSet<>();
        for (String uri : request.redirectUris()) {
            Optional<String> checked = OAuthUriPolicy.validateRedirectUri(uri);
            if (checked.isEmpty()) {
                return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_REDIRECT_URI);
            }
            validatedRedirects.add(checked.orElseThrow());
        }

        if (request.grantTypes() != null && !request.grantTypes().isEmpty()) {
            if (!request.grantTypes().contains("authorization_code")
                    || !SUPPORTED_GRANT_TYPES.containsAll(request.grantTypes())) {
                return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT_METADATA);
            }
        }
        if (request.responseTypes() != null && !request.responseTypes().isEmpty()) {
            if (request.responseTypes().size() != 1 || !"code".equals(request.responseTypes().getFirst())) {
                return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT_METADATA);
            }
        }

        OAuthClientAuthMethod authMethod = OAuthClientAuthMethod.NONE;
        if (request.tokenEndpointAuthMethod() != null && !request.tokenEndpointAuthMethod().isBlank()) {
            Optional<OAuthClientAuthMethod> parsed = OAuthClientAuthMethod
                    .fromWireValue(request.tokenEndpointAuthMethod().strip());
            if (parsed.isEmpty()) {
                return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT_METADATA);
            }
            authMethod = parsed.orElseThrow();
        }

        String rawName = request.clientName() == null || request.clientName().isBlank()
                ? "Dynamic MCP Client"
                : request.clientName().strip();
        if (rawName.length() > CLIENT_NAME_MAX) {
            return new DcrOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT_METADATA);
        }

        RegisteredClient created = persistNewClient(rawName, List.copyOf(validatedRedirects),
                OAuthRegistrationKind.DCR, authMethod, "dcr:anonymous");
        return new DcrOutcome.Registered(created);
    }

    /** Registers a client manually on behalf of the authenticated owner and records {@code OAUTH_CLIENT_ADDED}. */
    public RegisteredClient registerManualClient(ManualClientCommand command, OwnerIdentity actor) {
        if (command == null || command.clientName() == null || command.clientName().isBlank()) {
            throw ValidationException.invalid("client_name", ValidationReason.REQUIRED);
        }
        String trimmedName = command.clientName().strip();
        if (trimmedName.length() > CLIENT_NAME_MAX) {
            throw ValidationException.invalid("client_name", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(CLIENT_NAME_MAX));
        }
        List<String> redirects = OAuthUriPolicy.requireValidRedirectUris(command.redirectUris());
        OAuthClientAuthMethod authMethod = command.authMethod() == null
                ? OAuthClientAuthMethod.NONE
                : command.authMethod();

        return audit.recordFirst(actor, OwnerAction.OAUTH_CLIENT_ADDED, trimmedName,
                () -> persistNewClient(trimmedName, redirects, OAuthRegistrationKind.MANUAL, authMethod, actor.value()),
                created -> "client_id=" + created.client().clientId() + " auth_method=" + authMethod.wireValue()
                        + " redirects=" + redirects.size());
    }

    /**
     * Revokes an OAuth client and cascades revocation to every live {@code oauth_token_family} issued to it so active
     * access and refresh tokens stop working immediately. As {@code host-key-revoke} does, a client that is revoked already
     * (also one revoked by another owner action between the read and the update) is no live client: the answer is
     * NOT_FOUND, nothing changes and no audit row is written.
     *
     * @throws LookupException NOT_FOUND when no live client has that ID
     */
    public int revokeClient(String clientId, OwnerIdentity actor) {
        if (clientId == null || clientId.isBlank()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        String trimmedId = clientId.strip();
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
        }, count -> "client_name=" + existing.clientName() + " cascaded_families=" + count);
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
    public OAuthTokenFamily revokeTokenFamily(String familyId, OwnerIdentity actor) {
        if (familyId == null || familyId.isBlank()) {
            throw ValidationException.invalid("family_id", ValidationReason.REQUIRED);
        }
        String trimmedId = familyId.strip();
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
    public Optional<OAuthClient> findClient(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return Optional.empty();
        }
        return clients.findByClientId(clientId.strip()).map(this::toDomain);
    }

    @Transactional(readOnly = true)
    public List<OAuthTokenFamily> listFamilies() {
        return tokens.findAllFamiliesOrdered();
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
                row.clientName(),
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
