// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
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
@RequiredArgsConstructor
public class OAuthTokenController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TokenResponseBody(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("refresh_token") @Nullable String refreshToken,
            @JsonProperty("scope") @Nullable String scope) {
    }

    private final OAuthEndpointPolicy policy;
    private final OAuthTokenService tokens;

    @PostMapping(path = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TokenResponseBody> token(
            @RequestBody(required = false) @Nullable MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            HttpServletRequest request) {
        rejectQueryString(request);
        return token(form, authorizationHeader);
    }

    ResponseEntity<TokenResponseBody> token(@Nullable MultiValueMap<String, String> form,
            @Nullable String authorizationHeader) {
        OAuthOperationalState state = policy.effectiveState();
        if (state == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        MultiValueMap<String, String> validatedForm = rejectDuplicateParameters(form);
        if (state == OAuthOperationalState.PAUSED
                && Objects.equals(OAuthGrantType.AUTHORIZATION_CODE.wireValue(), validatedForm.getFirst("grant_type"))) {
            throw OAuthProtocolException.tokenPaused(OAuthGrantType.AUTHORIZATION_CODE);
        }
        ClientCredentials credentials = new ClientCredentials(authorizationHeader, validatedForm.getFirst("client_id"),
                validatedForm.getFirst("client_secret"));
        TokenOutcome outcome = tokens.exchange(new TokenRequest(
                validatedForm.getFirst("grant_type"),
                validatedForm.getFirst("code"),
                validatedForm.getFirst("redirect_uri"),
                validatedForm.getFirst("code_verifier"),
                validatedForm.getFirst("refresh_token"),
                validatedForm.getFirst("resource"),
                validatedForm.getFirst("scope"),
                credentials,
                policy.tokenPolicy()));
        return switch (outcome) {
            case TokenOutcome.Rejected rejected -> {
                OAuthErrorCode errorCode = OAuthErrorCode.fromProtocolError(rejected.error());
                boolean challenge = challenges(errorCode, authorizationHeader);
                throw OAuthProtocolException.tokenRefused(errorCode, challenge,
                        knownGrantType(validatedForm.getFirst("grant_type")));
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
            @RequestBody(required = false) @Nullable MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            HttpServletRequest request) {
        rejectQueryString(request);
        return revoke(form, authorizationHeader);
    }

    ResponseEntity<Void> revoke(@Nullable MultiValueMap<String, String> form, @Nullable String authorizationHeader) {
        if (policy.effectiveState() == OAuthOperationalState.OFF) {
            return ResponseEntity.notFound().build();
        }
        MultiValueMap<String, String> validatedForm = rejectDuplicateParameters(form);
        ClientCredentials credentials = new ClientCredentials(authorizationHeader, validatedForm.getFirst("client_id"),
                validatedForm.getFirst("client_secret"));
        RevokeOutcome outcome = tokens.revoke(new RevokeRequest(
                validatedForm.getFirst("token"),
                validatedForm.getFirst("token_type_hint"),
                credentials,
                policy.tokenPolicy()));
        return switch (outcome) {
            case RevokeOutcome.Rejected rejected -> {
                OAuthErrorCode errorCode = OAuthErrorCode.fromProtocolError(rejected.error());
                boolean challenge = challenges(errorCode, authorizationHeader);
                throw OAuthProtocolException.revokeRefused(errorCode, challenge);
            }
            case RevokeOutcome.Succeeded ignored -> ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .build();
        };
    }

    private static void rejectQueryString(@Nullable HttpServletRequest request) {
        if (request != null && request.getQueryString() != null) {
            throw OAuthProtocolException.malformed("query_string_forbidden");
        }
    }

    private static MultiValueMap<String, String> rejectDuplicateParameters(
            @Nullable MultiValueMap<String, String> form) {
        if (form == null) {
            throw OAuthProtocolException.malformed("missing_form_body");
        }
        for (List<String> values : form.values()) {
            if (values.size() > 1) {
                throw OAuthProtocolException.malformed("duplicate_form_parameter");
            }
        }
        return form;
    }

    private static String knownGrantType(@Nullable String grantType) {
        if (grantType == null || grantType.isBlank()) {
            return "missing";
        }
        return OAuthGrantType.fromWireValue(grantType)
                .map(OAuthGrantType::wireValue)
                .orElse("other");
    }

    /**
     * RFC 6749 section 5.2: an {@code invalid_client} of a client that tried the {@code Authorization} header is answered
     * with a challenge. It names Basic, the one scheme these endpoints take, whatever the client sent.
     */
    private static boolean challenges(OAuthErrorCode errorCode, @Nullable String authorizationHeader) {
        return errorCode == OAuthErrorCode.INVALID_CLIENT && StringUtils.hasText(authorizationHeader);
    }
}
