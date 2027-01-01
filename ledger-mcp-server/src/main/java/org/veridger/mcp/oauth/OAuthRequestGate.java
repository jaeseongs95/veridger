// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.VisibleText;
import org.veridger.mcp.security.PublicRequestSizeFilter;
import org.veridger.mcp.security.TransportOriginAuthorization;

/**
 * What every request of the OAuth endpoints has to pass before an endpoint sees it. The filters of the authorization
 * server answer a request inside the security chain, so the rules that are not part of the protocol stand before them,
 * in this order: Origin (403), body size and type (413, 415), Accept (406), query string (400), OAuth switched off
 * (404), repeated or missing form parameters (400), and the pause of new connections (503).
 */
@NullMarked
final class OAuthRequestGate extends OncePerRequestFilter {

    private static final RequestMatcher DOCUMENTS = new OrRequestMatcher(
            get("/.well-known/oauth-protected-resource"), get("/.well-known/oauth-protected-resource/**"),
            get("/.well-known/oauth-authorization-server"), get("/.well-known/jwks.json"));
    static final RequestMatcher TOKEN = post("/oauth/token");
    static final RequestMatcher REVOKE = post("/oauth/revoke");
    private static final RequestMatcher REGISTER = post("/oauth/register");

    /** Set on every request of these endpoints; {@link OAuthFailureDocument} finds it again on the error dispatch. */
    static final String ENTERED = OAuthRequestGate.class.getName() + ".entered";

    private final OAuthEndpointPolicy policy;
    private final TransportOriginAuthorization origin;
    private final PublicRequestSizeFilter size;
    private final HandlerExceptionResolver errors;
    private final boolean registration;

    OAuthRequestGate(OAuthEndpointPolicy policy, TransportOriginAuthorization origin, PublicRequestSizeFilter size,
            HandlerExceptionResolver errors, boolean registration) {
        this.policy = policy;
        this.origin = origin;
        this.size = size;
        this.errors = errors;
        this.registration = registration;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // the filters behind the gate answer outside the dispatcher, so a failure of the data layer, or of a form
        // that the container cannot read, is rendered here; any other one reaches the error dispatch
        request.setAttribute(ENTERED, Boolean.TRUE);
        try {
            admit(request, response, chain);
        } catch (LedgerException | DataAccessException | TransactionException
                | IllegalStateException failure) {
            // the key set filter of the framework wraps the refusal that it was given
            Exception refusal = failure.getCause() instanceof LedgerException cause ? cause : failure;
            if (errors.resolveException(request, response, null, refusal) == null) {
                throw failure;
            }
        }
    }

    private void admit(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean document = DOCUMENTS.matches(request);
        boolean form = TOKEN.matches(request) || REVOKE.matches(request);
        boolean posted = form || REGISTER.matches(request);
        if (!document && !posted) {
            chain.doFilter(request, response);
            return;
        }
        if (!origin.allows(request)) {
            response.sendError(HttpStatus.FORBIDDEN.value());
            return;
        }
        if (document) {
            if (acceptsJson(request, response) && isOn(response)) {
                chain.doFilter(request, new WithoutCharset(response));
            }
            return;
        }
        size.doFilter(request, response, (bounded, answer) -> {
            HttpServletRequest read = (HttpServletRequest) bounded;
            HttpServletResponse written = (HttpServletResponse) answer;
            if (form ? admitsForm(read, written) : admitsRegistration(read, written)) {
                chain.doFilter(read, written);
            }
        });
    }

    private boolean admitsRegistration(HttpServletRequest request, HttpServletResponse response) {
        // without dynamic registration there is no endpoint here, and the path is answered like any unknown one
        if (!registration) {
            return true;
        }
        // as for a form, the state is looked at before the body, so that the answer does not depend on it
        if (refusesType(request, response, MediaType.APPLICATION_JSON) || !acceptsJson(request, response)
                || !isOn(response)) {
            return false;
        }
        if (!policy.dcrEnabled()) {
            return notFound(response);
        }
        return policy.effectiveState() != OAuthOperationalState.PAUSED || refuse(request, response,
                OAuthProtocolException.unreported(OAuthErrorCode.TEMPORARILY_UNAVAILABLE));
    }

    private boolean admitsForm(HttpServletRequest request, HttpServletResponse response) {
        if (refusesType(request, response, MediaType.APPLICATION_FORM_URLENCODED) || !acceptsJson(request, response)) {
            return false;
        }
        if (request.getQueryString() != null) {
            return refuse(request, response, OAuthProtocolException.malformed("query_string_forbidden"));
        }
        if (!isOn(response)) {
            return false;
        }
        Map<String, String[]> parameters = request.getParameterMap();
        if (parameters.isEmpty()) {
            return refuse(request, response, OAuthProtocolException.malformed("missing_form_body"));
        }
        if (parameters.values().stream().anyMatch(values -> values.length > 1)) {
            return refuse(request, response, OAuthProtocolException.malformed("duplicate_form_parameter"));
        }
        if (TOKEN.matches(request)
                && Objects.equals(OAuthGrantType.AUTHORIZATION_CODE.wireValue(), request.getParameter("grant_type"))
                && policy.effectiveState() == OAuthOperationalState.PAUSED) {
            return refuse(request, response, OAuthProtocolException.tokenPaused());
        }
        // a request that names nothing to do is refused before its client is asked for
        String required = TOKEN.matches(request) ? "grant_type" : "token";
        if (!VisibleText.hasVisibleGlyph(request.getParameter(required))) {
            return refuse(request, response, TOKEN.matches(request)
                    ? OAuthProtocolException.tokenRefused(OAuthErrorCode.INVALID_REQUEST, false, "missing")
                    : OAuthProtocolException.revokeRefused(OAuthErrorCode.INVALID_REQUEST, false));
        }
        return true;
    }

    private boolean isOn(HttpServletResponse response) {
        return policy.effectiveState() != OAuthOperationalState.OFF || notFound(response);
    }

    private static boolean notFound(HttpServletResponse response) {
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return false;
    }

    /** Whether the body is not of the expected type, which is then answered. */
    private boolean refusesType(HttpServletRequest request, HttpServletResponse response, MediaType expected) {
        String header = request.getContentType();
        // the size filter has already refused a Content-Type that cannot be parsed
        MediaType type = VisibleText.hasVisibleGlyph(header) ? MediaType.parseMediaType(header) : null;
        if (type != null && expected.includes(type)) {
            return false;
        }
        refuse(request, response, new HttpMediaTypeNotSupportedException(type, List.of(expected), HttpMethod.POST));
        return true;
    }

    private boolean acceptsJson(HttpServletRequest request, HttpServletResponse response) {
        try {
            if (new HeaderContentNegotiationStrategy().resolveMediaTypes(new ServletWebRequest(request)).stream()
                    .anyMatch(MediaType.APPLICATION_JSON::isCompatibleWith)) {
                return true;
            }
        } catch (HttpMediaTypeNotAcceptableException unreadable) {
            return refuse(request, response, unreadable);
        }
        return refuse(request, response, new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON)));
    }

    /** Answers the refusal as the error advice of the server renders it; the request does not go on. */
    private boolean refuse(HttpServletRequest request, HttpServletResponse response, Exception refusal) {
        errors.resolveException(request, response, null, refusal);
        return false;
    }

    /**
     * A document written through a writer would be labelled with the container's default charset, which JSON does not
     * take (RFC 8259 section 11) and which the key set filter of the framework does not set itself. The writer is
     * therefore made over the stream, so the {@code Content-Type} stays as the filter set it.
     */
    private static final class WithoutCharset extends HttpServletResponseWrapper {

        private @Nullable PrintWriter writer;

        private WithoutCharset(HttpServletResponse response) {
            super(response);
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            // a response has one writer, and what one writer holds back is not lost to a second
            if (writer == null) {
                writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), StandardCharsets.UTF_8));
            }
            return writer;
        }
    }

    private static RequestMatcher get(String pattern) {
        return PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, pattern);
    }

    private static RequestMatcher post(String pattern) {
        return PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, pattern);
    }
}
