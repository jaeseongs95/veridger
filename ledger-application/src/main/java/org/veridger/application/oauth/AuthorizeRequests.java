// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.ValidatedAuthorizeRequest;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthResponseType;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.VisibleText;

/** Checks an authorization request against the settings of OAuth and the registered client that it names. */
@Component
@RequiredArgsConstructor
class AuthorizeRequests {

    private static final Pattern PKCE_CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43,128}");

    private final OAuthClientRepository clients;
    private final OAuthSettingRepository settings;
    private final LedgerJson json;

    /** Refuses every request while OAuth is off or paused; answers the hosts that a dynamically registered client may use. */
    List<String> requireActive() {
        OAuthSettingRepository.SettingRow row = settings.read();
        if (row.opState() == OAuthOperationalState.OFF) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth", ErrorPhrase.OAUTH_DISABLED.text()));
        }
        if (row.opState() == OAuthOperationalState.PAUSED) {
            throw ValidationException.invalid("oauth", ValidationReason.OAUTH_PAUSED);
        }
        JsonDocument hostsJson = row.dcrRedirectHostsJson();
        return hostsJson == null ? List.of() : List.of(json.read(hostsJson, String[].class));
    }

    /** Checks all parts of a request, the client and its redirect URI first. */
    ValidatedAuthorizeRequest check(@Nullable AuthorizeQuery query) {
        List<String> allowedDcrHosts = requireActive();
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
        String state = checkedState(query.state());
        String expectedResource = OAuthUriPolicy.canonicalHttpUri(query.expectedResourceUri())
                .orElseThrow(() -> ValidationException.invalid("resource", ValidationReason.REQUIRED));
        String resolvedResource = expectedResource;
        String asked = query.resource();
        if (asked != null && !VisibleText.token(asked).isEmpty()) {
            String requestedResource = OAuthUriPolicy.canonicalHttpUri(asked)
                    .orElseThrow(() -> ValidationException.invalid("resource", ValidationReason.UNKNOWN_VALUE,
                            List.of(expectedResource), asked));
            if (!Objects.equals(expectedResource, requestedResource)) {
                throw ValidationException.invalid("resource", ValidationReason.UNKNOWN_VALUE,
                        List.of(expectedResource), asked);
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

    OAuthClient requireLiveRegisteredClient(@Nullable String clientId, @Nullable String redirectUri,
            List<String> allowedDcrHosts) {
        String id = VisibleText.token(clientId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("client_id", ValidationReason.REQUIRED);
        }
        ClientRow row = clients.findByClientId(id)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", id)));
        String[] uris = json.read(row.redirectUrisJson(), String[].class);
        OAuthClient client = new OAuthClient(row.clientId(), row.secretHash(),
                Objects.requireNonNull(row.clientName(), "clientName"), List.of(uris), row.registrationKind(),
                row.authMethod(), row.createdAt(), row.createdBy(), row.revokedAt(), row.revokedBy());
        if (!client.isLive()) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", client.clientId()));
        }
        if (redirectUri == null || OAuthUriPolicy.validateRedirectUri(redirectUri).isEmpty()) {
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

    static @Nullable String checkedState(@Nullable String state) {
        if (state == null || VisibleText.isBlank("state", state)) {
            return null;
        }
        if (state.length() > OAuthConsentService.MAX_STATE_LENGTH) {
            throw ValidationException.invalid("state", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(OAuthConsentService.MAX_STATE_LENGTH));
        }
        return state;
    }
}
