// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.IdGenerator;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.mcp.oauth.OAuthErrorBody;
import org.veridger.mcp.oauth.OAuthErrorCode;
import org.veridger.mcp.oauth.OAuthProtocolException;
import org.veridger.mcp.upload.ClientVersionRefusal;

/**
 * The one handler of HTTP errors of the server, with the same structure as the one of the admin web: the handler of Spring
 * renders the standard exceptions as problem details, this class adds the failures of the server itself (a request body
 * that is too large, or an OAuth 2.1 protocol error), the business failures that an HTTP endpoint of the server lets through
 * (the CI API and the file transfers, {@link #status(LedgerException)}), and a last catch-all that logs the failure with a
 * trace id and answers with a plain sentence and nothing of the original failure. Tool failures are not HTTP errors; they are
 * tool results (see {@code ToolErrorMapper}). The sentences are English: the client is a model (see
 * {@code McpMessagesConfiguration}).
 */
@RestControllerAdvice
@NullMarked
@Slf4j
@RequiredArgsConstructor
public class McpHttpExceptionAdvice extends ResponseEntityExceptionHandler {

    /**
     * The headers that a standard error of Spring sets for its problem response: the methods ({@code Allow}, of a 405) or the
     * media types ({@code Accept} and {@code Accept-Patch}, of a 415 or a 406) that the resource accepts.
     */
    private static final List<String> PROBLEM_HEADERS = List.of(HttpHeaders.ALLOW, HttpHeaders.ACCEPT,
            HttpHeaders.ACCEPT_PATCH);

    private final MessageSourceAccessor messages;
    private final IdGenerator ids;

    /** RFC 6749 section 5.2 / RFC 7591 JSON protocol errors on {@code /oauth/*}. */
    @ExceptionHandler(OAuthProtocolException.class)
    ResponseEntity<Object> oauthProtocolError(OAuthProtocolException failure) {
        logRefusal(failure);
        HttpStatus status = switch (failure.code()) {
            case INVALID_CLIENT -> HttpStatus.UNAUTHORIZED;
            case TEMPORARILY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache");
        if (failure.basicChallenge()) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"veridger-oauth\"");
        }
        return builder.body(new OAuthErrorBody(failure.code().wireValue()));
    }

    /** The one place that logs a refused token or revoke request: fixed words only, nothing of the request. */
    private static void logRefusal(OAuthProtocolException failure) {
        String error = failure.code().wireValue();
        switch (failure.source()) {
            case TOKEN -> {
                if (failure.reason() == null) {
                    LOG.info("oauth token rejected: grant_type={} error={} challenge={}", failure.grantType(), error,
                            failure.basicChallenge());
                } else {
                    LOG.info("oauth token rejected: grant_type={} error={} reason={}", failure.grantType(), error,
                            failure.reason());
                }
            }
            case REVOKE -> LOG.info("oauth revoke rejected: error={} challenge={}", error, failure.basicChallenge());
            case ENDPOINT -> LOG.info("oauth endpoint rejected: error={} reason={}", error, failure.reason());
            case UNREPORTED -> {
            }
        }
    }

    /**
     * A body that cannot be read. At the registration endpoint that is RFC 7591 section 3.2.2 {@code
     * invalid_client_metadata}; elsewhere the standard problem document.
     */
    @Override
    protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException failure,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if ("/oauth/register".equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                RequestAttributes.SCOPE_REQUEST))) {
            return oauthProtocolError(new OAuthProtocolException(OAuthErrorCode.INVALID_CLIENT_METADATA));
        }
        return super.handleHttpMessageNotReadable(failure, headers, status, request);
    }

    /** The one place that logs a refused token or revoke request: fixed words only, nothing of the request. */
    private static void logRefusal(OAuthProtocolException failure) {
        String error = failure.code().wireValue();
        switch (failure.source()) {
            case TOKEN -> {
                if (failure.reason() == null) {
                    LOG.info("oauth token rejected: grant_type={} error={} challenge={}", failure.grantType(), error,
                            failure.basicChallenge());
                } else {
                    LOG.info("oauth token rejected: grant_type={} error={} reason={}", failure.grantType(), error,
                            failure.reason());
                }
            }
            case REVOKE -> LOG.info("oauth revoke rejected: error={} challenge={}", error, failure.basicChallenge());
            case ENDPOINT -> LOG.info("oauth endpoint rejected: error={} reason={}", error, failure.reason());
            case UNREPORTED -> {
            }
        }
    }

    /**
     * A file transfer of a client of another major version than the server: 400 with {@code application/problem+json}, the
     * code {@code CLIENT_VERSION_UNSUPPORTED}, the sentence of that code and the major version of the server
     * ({@code serverMajor}), so the client can name the release to install. Nothing of the transfer was read or changed.
     */
    @ExceptionHandler(ClientVersionRefusal.class)
    ResponseEntity<Object> clientVersion(ClientVersionRefusal refusal) {
        HttpStatus status = HttpStatus.BAD_REQUEST;
        String serverMajor = Integer.toString(refusal.serverMajor());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, messages.getMessage(
                McpHttpCode.CLIENT_VERSION_UNSUPPORTED.messageKey(), new Object[] {refusal.clientVersion(), serverMajor}));
        problem.setProperty("code", McpHttpCode.CLIENT_VERSION_UNSUPPORTED.name());
        problem.setProperty("serverMajor", refusal.serverMajor());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }

    /**
     * A business failure of an HTTP endpoint (the CI API under {@code /api/ci/} and the file transfers under
     * {@code /attachments/} and {@code /tests/ingest-chunk}): the status of {@link #status(LedgerException)}, no caching and
     * a JSON body that carries only the code token, so nothing of the request or of the stored rows is echoed. An
     * infrastructure failure is logged here with its cause; the others are refusals of the request.
     */
    @ExceptionHandler(LedgerException.class)
    ResponseEntity<Object> refused(LedgerException failure) {
        if (failure instanceof InfrastructureException) {
            LOG.error("the request failed with {}", failure.code().token(), failure);
        }
        return ResponseEntity.status(status(failure)).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(new CodeBody(failure.code().token()));
    }

    /**
     * The one mapping of a business failure to an HTTP status, for every HTTP endpoint of the server, so that one failure has
     * one status whatever the path. A rejected or revoked CI credential is 401 and a rate-limited OIDC exchange is 429; else
     * by category: TRUST 403, VALIDATION 400, LOOKUP 404, CONFLICT and TRANSITION 409, ADMIN 403 (the refusals of the owner's
     * console; no endpoint of this server throws one, they are mapped so that the switch stays complete) and INFRASTRUCTURE
     * 503. Only a 5xx asks the client to send the request again later.
     */
    public static HttpStatus status(LedgerException failure) {
        if (failure.code() == TrustCode.CI_CREDENTIAL_INVALID || failure.code() == TrustCode.CI_OIDC_REJECTED) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (failure.code() == TrustCode.CI_OIDC_RATE_LIMITED) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        return switch (failure.category()) {
            case TRUST, ADMIN -> HttpStatus.FORBIDDEN;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case LOOKUP -> HttpStatus.NOT_FOUND;
            case CONFLICT, TRANSITION -> HttpStatus.CONFLICT;
            case INFRASTRUCTURE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    /** The body of a business failure of an HTTP endpoint: its code token, nothing else. */
    public record CodeBody(String code) {
    }

    /** The body is larger than the limit: 413 with {@code application/problem+json} and code {@code PAYLOAD_TOO_LARGE}. */
    @ExceptionHandler(RequestTooLargeException.class)
    ResponseEntity<Object> tooLarge() {
        HttpStatus status = HttpStatus.CONTENT_TOO_LARGE;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(status, McpHttpCode.PAYLOAD_TOO_LARGE));
    }

    /**
     * Standard Spring MVC errors (e.g. 415 from RequestSizeFilter; 413 of a multipart body over the limit, which carries the
     * code PAYLOAD_TOO_LARGE like the other 413) also render as {@code application/problem+json} even when the caller sent
     * {@code Accept: text/event-stream}. The problem response carries only the headers of {@link #PROBLEM_HEADERS}, the ones
     * that tell the client what the resource accepts; any other header of the error is not forwarded.
     */
    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(Exception failure, @Nullable Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(failure, body, headers, status, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            if (failure instanceof MaxUploadSizeExceededException) {
                problem.setProperty("code", McpHttpCode.PAYLOAD_TOO_LARGE.name());
            }
            HttpHeaders updated = new HttpHeaders();
            for (String name : PROBLEM_HEADERS) {
                List<String> values = response.getHeaders().getOrEmpty(name);
                if (!values.isEmpty()) {
                    updated.addAll(name, values);
                }
            }
            updated.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
            return new ResponseEntity<>(problem, updated, response.getStatusCode());
        }
        return response;
    }

    /** The boundary: anything unexpected is logged with its cause and answered without any internal detail. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpected(Exception failure) {
        String traceId = ids.generateId().toString();
        LOG.error("the request failed with {} (trace {})", McpHttpCode.INTERNAL_ERROR, traceId, failure);
        ProblemDetail problem = problem(HttpStatus.INTERNAL_SERVER_ERROR, McpHttpCode.INTERNAL_ERROR);
        problem.setProperty("traceId", traceId);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    private ProblemDetail problem(HttpStatus status, McpHttpCode code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, messages.getMessage(code.messageKey()));
        problem.setProperty("code", code.name());
        return problem;
    }
}
