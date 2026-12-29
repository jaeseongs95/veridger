// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.client.mcp.OAuthCallbacks;

/**
 * The address that the browser comes back to from a sign-in of {@code mcp-check --oauth}. A browser knows no secret of this program:
 * what lets a request count is the {@code state} of the sign-in, and the address answers while a sign-in waits only.
 */
@RestController
@RequiredArgsConstructor
class OAuthCallbackController {

    private static final MediaType TEXT = new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);

    private final SignInAccess signIns;

    @GetMapping(OAuthCallbacks.PATH)
    ResponseEntity<String> receive(HttpServletRequest request) {
        return signIns.callbacks().flatMap(callbacks -> callbacks.receive(request.getMethod(), request.getQueryString())).map(answer -> {
            ResponseEntity.BodyBuilder response = ResponseEntity.status(answer.status()).contentType(TEXT);
            if (answer.status() == HttpStatus.METHOD_NOT_ALLOWED.value()) {
                response.header(HttpHeaders.ALLOW, HttpMethod.GET.name());
            }
            return response.body(answer.text());
        }).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
