// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.util.IdGenerator;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.veridger.mcp.oauth.OAuthErrorBody;
import org.veridger.mcp.oauth.OAuthErrorCode;
import org.veridger.mcp.oauth.OAuthProtocolException;
import org.veridger.mcp.upload.ClientVersionRefusal;

/**
 * The one handler of HTTP errors of the server, with the same structure as the one of the admin web: the handler of Spring
 * renders the standard exceptions as problem details, this class adds the failures of the server itself (a request body
 * that is too large, or an OAuth 2.1 protocol error) and a last catch-all that logs the failure with a trace id and answers
 * with a plain sentence and nothing of the original failure. Tool failures are not HTTP errors; they are tool results
 * (see {@code ToolErrorMapper}). The sentences are English: the client is a model (see {@code McpMessagesConfiguration}).
 */
@RestControllerAdvice
@NullMarked
public class McpHttpExceptionAdvice extends ResponseEntityExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(McpHttpExceptionAdvice.class);

    /**
     * The headers that a standard error of Spring sets for its problem response: the methods ({@code Allow}, of a 405) or the
     * media types ({@code Accept} and {@code Accept-Patch}, of a 415 or a 406) that the resource accepts.
     */
    private static final List<String> PROBLEM_HEADERS = List.of(HttpHeaders.ALLOW, HttpHeaders.ACCEPT,
            HttpHeaders.ACCEPT_PATCH);

    private final MessageSourceAccessor messages;
    private final IdGenerator ids;

    public McpHttpExceptionAdvice(MessageSourceAccessor modelMessages, IdGenerator ids) {
        this.messages = modelMessages;
        this.ids = ids;
    }

    /** RFC 6749 section 5.2 / RFC 7591 JSON protocol errors on {@code /oauth/*}. */
    @ExceptionHandler(OAuthProtocolException.class)
    ResponseEntity<Object> oauthProtocolError(OAuthProtocolException failure) {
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

    /** The body is larger than the limit: 413 with {@code application/problem+json} and code {@code PAYLOAD_TOO_LARGE}. */
    @ExceptionHandler(RequestTooLargeException.class)
    ResponseEntity<Object> tooLarge(RequestTooLargeException failure) {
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
