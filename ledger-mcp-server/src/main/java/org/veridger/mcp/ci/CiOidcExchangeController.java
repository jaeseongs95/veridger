// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiOidcExchangeService.ExchangeResult;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;

/**
 * Exchanges a vendor-neutral OIDC JWT for a short-lived database-verified CI credential ({@code vdc_}).
 */
@RestController
public class CiOidcExchangeController {

    private static final String BEARER_PREFIX = "Bearer ";

    public record ExchangeRequest(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("token") String token,
            @JsonProperty("ttl_seconds") Integer ttlSeconds) {
    }

    public record ExchangeResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") int expiresIn,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("scopes") List<String> scopes) {
    }

    public record CiErrorResponse(String code) {
    }

    private final CiOidcExchangeService exchangeService;

    public CiOidcExchangeController(CiOidcExchangeService exchangeService) {
        this.exchangeService = exchangeService;
    }

    @PostMapping(path = CiApiSecurityConfiguration.OIDC_EXCHANGE_PATH,
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ExchangeResponse> exchange(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody ExchangeRequest request) {
        String rawJwt = extractBearer(authorization);
        if (rawJwt == null && request != null) {
            rawJwt = request.token();
        }
        String projectId = request == null ? null : request.projectId();
        Integer ttl = request == null ? null : request.ttlSeconds();
        ExchangeResult result = exchangeService.exchange(projectId, rawJwt, ttl);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(new ExchangeResponse(result.accessToken(), "Bearer", result.expiresInSeconds(),
                        result.expiresAt(), result.projectId(), result.scopes()));
    }

    @ExceptionHandler(LedgerException.class)
    ResponseEntity<CiErrorResponse> ledgerError(LedgerException error) {
        HttpStatus status = mapStatus(error);
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new CiErrorResponse(error.code().token()));
    }

    static HttpStatus mapStatus(LedgerException error) {
        if (error.code() == TrustCode.CI_CREDENTIAL_INVALID || error.code() == TrustCode.CI_OIDC_REJECTED) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (error.code() == TrustCode.CI_OIDC_RATE_LIMITED) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        return switch (error.category()) {
            case TRUST -> HttpStatus.FORBIDDEN;
            case LOOKUP -> HttpStatus.NOT_FOUND;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case CONFLICT, TRANSITION -> HttpStatus.CONFLICT;
            case INFRASTRUCTURE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
    }

    static String extractBearer(String authorization) {
        if (authorization == null) {
            return null;
        }
        String trimmed = authorization.strip();
        if (trimmed.length() <= BEARER_PREFIX.length()
                || !trimmed.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = trimmed.substring(BEARER_PREFIX.length()).strip();
        return token.isEmpty() ? null : token;
    }
}
