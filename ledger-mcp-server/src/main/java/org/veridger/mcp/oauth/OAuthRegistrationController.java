// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthResponseType;

/** RFC 7591 Dynamic Client Registration endpoint ({@code POST /oauth/register}). */
@RestController
@ConditionalOnOAuth
@ConditionalOnProperty(prefix = "ledger.mcp.oauth", name = "dcr-enabled", havingValue = "true")
public class OAuthRegistrationController {

    private static final List<String> SUPPORTED_GRANTS = OAuthGrantType.wireValues();
    private static final List<String> SUPPORTED_RESPONSES = OAuthResponseType.wireValues();

    public record RegistrationRequestBody(
            @JsonProperty("client_name") String clientName,
            @JsonProperty("redirect_uris") List<String> redirectUris,
            @JsonProperty("grant_types") @Nullable List<String> grantTypes,
            @JsonProperty("response_types") @Nullable List<String> responseTypes,
            @JsonProperty("token_endpoint_auth_method") @Nullable String tokenEndpointAuthMethod) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RegistrationResponseBody(
            @JsonProperty("client_id") String clientId,
            @JsonProperty("client_secret") @Nullable String clientSecret,
            @JsonProperty("client_id_issued_at") long clientIdIssuedAt,
            @JsonProperty("client_secret_expires_at") @Nullable Long clientSecretExpiresAt,
            @JsonProperty("client_name") String clientName,
            @JsonProperty("redirect_uris") List<String> redirectUris,
            @JsonProperty("grant_types") List<String> grantTypes,
            @JsonProperty("response_types") List<String> responseTypes,
            @JsonProperty("token_endpoint_auth_method") String tokenEndpointAuthMethod) {
    }

    private final OAuthEndpointPolicy policy;
    private final OAuthAdminService admin;

    public OAuthRegistrationController(OAuthEndpointPolicy policy, OAuthAdminService admin) {
        this.policy = policy;
        this.admin = admin;
    }

    @PostMapping(path = "/oauth/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RegistrationResponseBody> register(
            @RequestBody(required = false) @Nullable RegistrationRequestBody body) {
        OAuthOperationalState state = policy.effectiveState();
        if (state == OAuthOperationalState.OFF || !policy.dcrEnabled()) {
            return ResponseEntity.notFound().build();
        }
        if (state == OAuthOperationalState.PAUSED) {
            throw new OAuthProtocolException(OAuthErrorCode.TEMPORARILY_UNAVAILABLE);
        }
        if (body == null) {
            throw new OAuthProtocolException(OAuthErrorCode.INVALID_CLIENT_METADATA);
        }
        DcrOutcome outcome = register(new DcrRequest(
                body.clientName(),
                body.redirectUris(),
                body.grantTypes(),
                body.responseTypes(),
                body.tokenEndpointAuthMethod()));
        return switch (outcome) {
            case DcrOutcome.Rejected rejected ->
                throw new OAuthProtocolException(OAuthErrorCode.fromProtocolError(rejected.error()));
            case DcrOutcome.Registered registered -> ResponseEntity.status(HttpStatus.CREATED)
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .body(responseBody(registered.client()));
        };
    }

    /** The RFC 7591 section 3.2.1 answer for the client that was registered. */
    private static RegistrationResponseBody responseBody(RegisteredClient created) {
        OAuthClient client = created.client();
        Long secretExpiry = created.clientSecret() == null ? null : 0L;
        return new RegistrationResponseBody(
                client.clientId(),
                created.clientSecret(),
                client.createdAt().getEpochSecond(),
                secretExpiry,
                client.clientName(),
                client.redirectUris(),
                SUPPORTED_GRANTS,
                SUPPORTED_RESPONSES,
                client.authMethod().wireValue());
    }

    /**
     * Registers within the limit of live dynamic clients; a registration that lost the last free place to a concurrent
     * one (refused under the lock, with its transaction rolled back) is answered like one refused by the first count.
     */
    private DcrOutcome register(DcrRequest request) {
        try {
            return admin.registerDynamicClient(request, policy.dcrMaxClients());
        } catch (ConflictException lostRace) {
            if (lostRace.code() != ConflictCode.CONCURRENT_MODIFICATION) {
                throw lostRace;
            }
            return new DcrOutcome.Rejected(OAuthProtocolError.TEMPORARILY_UNAVAILABLE);
        }
    }
}
