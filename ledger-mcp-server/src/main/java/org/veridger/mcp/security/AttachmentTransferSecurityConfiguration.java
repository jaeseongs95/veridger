// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;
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
 * The file transfers of the local attachment client, {@code GET /attachments/download} and
 * {@code /attachments/upload-chunk}, carry no bearer token and no OAuth session: the credential of each is a short-lived
 * signed ticket that the server issued to an authenticated MCP call ({@code artifact_read}, {@code artifact_begin}), so
 * these two paths have a chain of their own that checks the ticket and nothing else. The Host allow list (the firewall),
 * the Origin rule and the stateless session are the same as for the MCP endpoint; every other path stays with the
 * bearer-token chain. The ticket is checked here, before the body is read, and again by the controller, which needs its
 * claims; a request without a valid ticket is answered with 403 and nothing of the ticket.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAttachments
public class AttachmentTransferSecurityConfiguration {

    static final String DOWNLOAD_PATH = "/attachments/download";
    static final String UPLOAD_PATH = "/attachments/upload-chunk";

    // CSRF protection is switched off for the upload path on purpose (java:S4502), and it is safe to do so:
    // - the chain is STATELESS and has no cookie, session or other credential that a browser attaches by itself; the only
    //   credential is the signed ticket in the X-Veridger-Upload header, which a cross-origin page cannot add to a request
    //   (a custom header makes the request subject to a CORS preflight), so a forged request carries no credential;
    // - the Origin rule (TransportOriginAuthorization) is still in force;
    // - the CSRF filter would read the multipart "_csrf" parameter and so parse the body before the ticket is checked,
    //   which this chain exists to avoid: the ticket is checked first, then the controller reads the body.
    @SuppressWarnings("java:S4502")
    @Bean
    @Order(1)
    SecurityFilterChain attachmentTransferSecurity(HttpSecurity http, TransportOriginAuthorization origin,
            AttachmentDownloadTickets downloads, AttachmentUploadTickets uploads) throws Exception {
        return http
                .securityMatcher(DOWNLOAD_PATH, UPLOAD_PATH)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.ignoringRequestMatchers(UPLOAD_PATH))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, DOWNLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.DOWNLOAD, value -> downloads.verify(value).isPresent())))
                        .requestMatchers(HttpMethod.GET, UPLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, value -> uploads.verify(value).isPresent())))
                        .requestMatchers(HttpMethod.POST, UPLOAD_PATH).access(AuthorizationManagers.allOf(origin,
                                ticket(TransferHeaders.UPLOAD, value -> uploads.verify(value).isPresent())))
                        .anyRequest().denyAll())
                .build();
    }

    private static AuthorizationManager<RequestAuthorizationContext> ticket(String header,
            Predicate<String> valid) {
        return (authentication, context) -> {
            List<String> values = Collections.list(context.getRequest().getHeaders(header));
            return new AuthorizationDecision(values.size() == 1 && valid.test(values.getFirst()));
        };
    }
}
