// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.DisconnectedClientHelper;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthResponseType;
import tools.jackson.databind.json.JsonMapper;

/**
 * RFC 7591 dynamic client registration by {@link OAuthAdminService}, as the converter, provider and answers of the
 * registration filter of the framework.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthClientRegistration implements AuthenticationConverter, AuthenticationProvider,
        AuthenticationSuccessHandler, AuthenticationFailureHandler {

    private static final List<String> SUPPORTED_GRANTS = OAuthGrantType.wireValues();
    private static final List<String> SUPPORTED_RESPONSES = OAuthResponseType.wireValues();
    private static final DisconnectedClientHelper GONE =
            new DisconnectedClientHelper(OAuthClientRegistration.class.getName());

    private final OAuthEndpointPolicy policy;
    private final OAuthAdminService admin;
    private final JsonMapper json;
    private final HandlerExceptionResolver errors;

    record RegistrationRequestBody(
            @JsonProperty("client_name") @Nullable String clientName,
            @JsonProperty("redirect_uris") @Nullable List<String> redirectUris,
            @JsonProperty("grant_types") @Nullable List<String> grantTypes,
            @JsonProperty("response_types") @Nullable List<String> responseTypes,
            @JsonProperty("token_endpoint_auth_method") @Nullable String tokenEndpointAuthMethod) {
    }

    /** A registration request, or after the provider its answer. */
    private static final class RegistrationToken extends AbstractAuthenticationToken {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient @Nullable RegistrationRequestBody request;
        private final transient @Nullable RegistrationResponseBody answer;

        private RegistrationToken(@Nullable RegistrationRequestBody request,
                @Nullable RegistrationResponseBody answer) {
            super(AuthorityUtils.NO_AUTHORITIES);
            this.request = request;
            this.answer = answer;
        }

        @Override
        public @Nullable Object getCredentials() {
            return null;
        }

        @Override
        public String getPrincipal() {
            return "";
        }
    }

    /**
     * A failure that is no refusal of the protocol. The filter would answer any exception as {@code invalid_request}
     * and drop it, so it is carried, suppressed in this one, past the filter: a failure of the converter or of the
     * provider reaches the error advice of the server as itself.
     */
    private static final class ServerFailure extends OAuth2AuthenticationException {

        @Serial
        private static final long serialVersionUID = 1L;

        private ServerFailure() {
            super("server_error");
        }
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        try {
            byte[] body = request.getInputStream().readAllBytes();
            if (body.length == 0) {
                return new RegistrationToken(null, null);
            }
            return new RegistrationToken((RegistrationRequestBody) new JacksonJsonHttpMessageConverter(json)
                    .read(RegistrationRequestBody.class,
                            read(new ServletServerHttpRequest(request).getHeaders(), body)), null);
        } catch (HttpMessageNotReadableException unreadable) {
            // RFC 7591 section 3.2.2: a registration that cannot be processed is answered with its error document
            throw OAuthClientAuthentication.refusal(OAuthErrorCode.INVALID_CLIENT_METADATA);
        } catch (IOException lost) {
            ServerFailure carrier = new ServerFailure();
            carrier.addSuppressed(new UncheckedIOException(lost));
            throw carrier;
        } catch (RuntimeException failure) {
            ServerFailure carrier = new ServerFailure();
            carrier.addSuppressed(failure);
            throw carrier;
        }
    }

    private static HttpInputMessage read(HttpHeaders headers, byte[] body) {
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(body);
            }

            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        try {
            return new RegistrationToken(null, answer(((RegistrationToken) authentication).request));
        } catch (OAuth2AuthenticationException refused) {
            throw refused;
        } catch (RuntimeException failure) {
            ServerFailure carrier = new ServerFailure();
            carrier.addSuppressed(failure);
            throw carrier;
        }
    }

    // the gate has looked at the state of the endpoint before the body was read
    private RegistrationResponseBody answer(@Nullable RegistrationRequestBody body) {
        if (body == null) {
            throw OAuthClientAuthentication.refusal(OAuthErrorCode.INVALID_CLIENT_METADATA);
        }
        DcrOutcome outcome = register(new DcrRequest(
                body.clientName(),
                body.redirectUris(),
                body.grantTypes(),
                body.responseTypes(),
                body.tokenEndpointAuthMethod()));
        return switch (outcome) {
            case DcrOutcome.Rejected rejected ->
                throw OAuthClientAuthentication.refusal(OAuthErrorCode.fromProtocolError(rejected.error()));
            case DcrOutcome.Registered registered -> responseBody(registered.client());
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

    @Override
    public boolean supports(Class<?> authentication) {
        return RegistrationToken.class.isAssignableFrom(authentication);
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        RegistrationResponseBody body = Objects.requireNonNull(((RegistrationToken) authentication).answer);
        ServletServerHttpResponse answer = new ServletServerHttpResponse(response);
        answer.setStatusCode(HttpStatus.CREATED);
        answer.getHeaders().setCacheControl(CacheControl.noStore());
        answer.getHeaders().set(HttpHeaders.PRAGMA, "no-cache");
        new JacksonJsonHttpMessageConverter(json).write(body, MediaType.APPLICATION_JSON, answer);
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) {
        if (exception instanceof ServerFailure carried) {
            Throwable failure = carried.getSuppressed()[0];
            // a client that went away while it sent its body is no failure of the server, and reads no answer
            if (failure instanceof UncheckedIOException && GONE.checkAndLogClientDisconnectedException(failure)) {
                response.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
                return;
            }
            throw (RuntimeException) failure;
        }
        errors.resolveException(request, response, null, OAuthProtocolException.unreported(OAuthErrorCode.fromWireValue(
                ((OAuth2AuthenticationException) exception).getError().getErrorCode())));
    }
}
