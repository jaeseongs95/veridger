// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.NullMarked;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;
import org.veridger.mcp.upload.TestIngestTickets;
import org.veridger.mcp.upload.TransferHeaders;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * The file transfers of the local client, {@code GET /attachments/download}, {@code /attachments/upload-chunk} and
 * {@code /tests/ingest-chunk}, carry no bearer token and no OAuth session: the credential of each is a short-lived signed
 * ticket that the server issued to an authenticated MCP call ({@code artifact_read}, {@code artifact_begin},
 * {@code ledger_test_results}), so these paths have a chain of their own that checks the ticket and nothing else. The Host allow list (the firewall),
 * the Origin rule and the stateless session are the same as for the MCP endpoint; every other path stays with the
 * bearer-token chain. The ticket is checked here, before the body is read, and again by the controller, which needs its
 * claims; a request without a valid ticket is answered with 403 and nothing of the ticket.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAttachments
@NullMarked
public class AttachmentTransferSecurityConfiguration {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";
    static final String TEST_INGEST_PATH = "/tests/ingest-chunk";

    // CSRF protection stays on for the upload path, with the signed ticket as the CSRF token (TransferTicketCsrf): the chain is
    // STATELESS and has no cookie, session or other credential that a browser attaches by itself, the ticket is the only
    // credential and a cross-origin page cannot add the X-Veridger-Upload header (a custom header makes the request subject to
    // a CORS preflight). The filter checks the ticket before the body is read, as the token is read from the header only.
    @Bean
    @Order(1)
    SecurityFilterChain attachmentTransferSecurity(HttpSecurity http, TransportOriginAuthorization origin,
            AttachmentDownloadTickets downloads, AttachmentUploadTickets uploads, TestIngestTickets testFiles) {
        Predicate<String> upload = value -> uploads.verify(value).isPresent();
        Predicate<String> testFile = value -> testFiles.verify(value).isPresent();
        return http
                .securityMatcher(DOWNLOAD_PATH, UPLOAD_PATH, TEST_INGEST_PATH)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(TransferTicketCsrf.repository(TransferHeaders.UPLOAD, upload.or(testFile)))
                        .csrfTokenRequestHandler(TransferTicketCsrf.handler()))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, DOWNLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.DOWNLOAD, value -> downloads.verify(value).isPresent())))
                        .requestMatchers(HttpMethod.GET, UPLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, upload)))
                        .requestMatchers(HttpMethod.POST, UPLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, upload)))
                        .requestMatchers(HttpMethod.PUT, UPLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, upload)))
                        .requestMatchers(HttpMethod.GET, TEST_INGEST_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, testFile)))
                        .requestMatchers(HttpMethod.POST, TEST_INGEST_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, testFile)))
                        .anyRequest().denyAll())
                .build();
    }

    private static AuthorizationManager<RequestAuthorizationContext> ticket(String header,
            Predicate<String> valid) {
        return (ignored, context) -> {
            List<String> values = Collections.list(context.getRequest().getHeaders(header));
            return new AuthorizationDecision(values.size() == 1 && valid.test(values.getFirst()));
        };
    }
}
