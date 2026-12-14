// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * OAuth 2.1 token exchange ({@code POST /oauth/token}) and RFC 7009 revocation ({@code POST /oauth/revoke}) endpoints.
 */
@RestController
@ConditionalOnOAuth
public class OAuthTokenController {

    private static final Logger LOG = LoggerFactory.getLogger(OAuthTokenController.class);

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TokenResponseBody(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("scope") String scope) {
    }

    private final OAuthEndpointPolicy policy;
    private final OAuthTokenService tokens;

    public OAuthTokenController(OAuthEndpointPolicy policy, OAuthTokenService tokens) {
        this.policy = policy;
        this.tokens = tokens;
    }

    @PostMapping(path = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TokenResponseBody> token(
            @RequestBody(required = false) MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            HttpServletRequest request) {
        rejectQueryString(request);
        return token(form, authorizationHeader);
    }

    ResponseEntity<TokenResponseBody> token(MultiValueMap<String, String> form, String authorizationHeader) {
        OAuthOperationalState state = policy.effectiveState();
        if (state == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        rejectDuplicateParameters(form);
        if (state == OAuthOperationalState.PAUSED
                && Objects.equals(OAuthGrantType.AUTHORIZATION_CODE.wireValue(), form.getFirst("grant_type"))) {
            LOG.info("oauth token rejected: grant_type={} error=temporarily_unavailable reason=oauth_paused",
                    OAuthGrantType.AUTHORIZATION_CODE.wireValue());
            throw new OAuthProtocolException(OAuthErrorCode.TEMPORARILY_UNAVAILABLE);
        }
        ClientCredentials credentials = new ClientCredentials(authorizationHeader, form.getFirst("client_id"),
                form.getFirst("client_secret"));
        TokenOutcome outcome = tokens.exchange(new TokenRequest(
                form.getFirst("grant_type"),
                form.getFirst("code"),
                form.getFirst("redirect_uri"),
                form.getFirst("code_verifier"),
                form.getFirst("refresh_token"),
                form.getFirst("resource"),
                form.getFirst("scope"),
                credentials,
                policy.tokenPolicy()));
        return switch (outcome) {
            case TokenOutcome.Rejected rejected -> {
                OAuthErrorCode errorCode = OAuthErrorCode.fromProtocolError(rejected.error());
                boolean challenge = hasBasicHeader(authorizationHeader) && errorCode == OAuthErrorCode.INVALID_CLIENT;
                LOG.info("oauth token rejected: grant_type={} error={} challenge={}",
                        knownGrantType(form.getFirst("grant_type")), errorCode.wireValue(), challenge);
                throw new OAuthProtocolException(errorCode, challenge);
            }
            case TokenOutcome.Issued issued -> ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .body(new TokenResponseBody(
                            issued.accessToken(),
                            issued.tokenType(),
                            issued.expiresIn(),
                            issued.refreshToken(),
                            issued.scope()));
        };
    }

    @PostMapping(path = "/oauth/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> revoke(
            @RequestBody(required = false) MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            HttpServletRequest request) {
        rejectQueryString(request);
        return revoke(form, authorizationHeader);
    }

    ResponseEntity<Void> revoke(MultiValueMap<String, String> form, String authorizationHeader) {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        rejectDuplicateParameters(form);
        ClientCredentials credentials = new ClientCredentials(authorizationHeader, form.getFirst("client_id"),
                form.getFirst("client_secret"));
        RevokeOutcome outcome = tokens.revoke(new RevokeRequest(
                form.getFirst("token"),
                form.getFirst("token_type_hint"),
                credentials,
                policy.tokenPolicy()));
        return switch (outcome) {
            case RevokeOutcome.Rejected rejected -> {
                OAuthErrorCode errorCode = OAuthErrorCode.fromProtocolError(rejected.error());
                boolean challenge = hasBasicHeader(authorizationHeader) && errorCode == OAuthErrorCode.INVALID_CLIENT;
                LOG.info("oauth revoke rejected: error={} challenge={}", errorCode.wireValue(), challenge);
                throw new OAuthProtocolException(errorCode, challenge);
            }
            case RevokeOutcome.Succeeded ignored -> ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .build();
        };
    }

    private static void rejectQueryString(HttpServletRequest request) {
        if (request != null && request.getQueryString() != null) {
            LOG.info("oauth endpoint rejected: error=invalid_request reason=query_string_forbidden");
            throw new OAuthProtocolException(OAuthErrorCode.INVALID_REQUEST);
        }
    }

    private static void rejectDuplicateParameters(MultiValueMap<String, String> form) {
        if (form == null) {
            LOG.info("oauth endpoint rejected: error=invalid_request reason=missing_form_body");
            throw new OAuthProtocolException(OAuthErrorCode.INVALID_REQUEST);
        }
        for (List<String> values : form.values()) {
            if (values != null && values.size() > 1) {
                LOG.info("oauth endpoint rejected: error=invalid_request reason=duplicate_form_parameter");
                throw new OAuthProtocolException(OAuthErrorCode.INVALID_REQUEST);
            }
        }
    }

    private static String knownGrantType(String grantType) {
        if (grantType == null || grantType.isBlank()) {
            return "missing";
        }
        return OAuthGrantType.fromWireValue(grantType)
                .map(OAuthGrantType::wireValue)
                .orElse("other");
    }

    private static boolean hasBasicHeader(String authorizationHeader) {
        return authorizationHeader != null && authorizationHeader.strip().regionMatches(true, 0, "Basic ", 0, 6);
    }
}
