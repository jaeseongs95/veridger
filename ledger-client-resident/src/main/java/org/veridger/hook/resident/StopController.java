// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /stop}: the program ends. The answer is sent before the end begins: the web server waits for the requests that
 * are being handled, not until their answers are on the connection. A newer client of another build asks this to replace the program; the owner can ask it with
 * {@code java -jar ledger-client-hook.jar stop}.
 */
@RestController
@RequiredArgsConstructor
final class StopController {

    private final ResidentLife life;

    @PostMapping("/stop")
    void stop(HttpServletResponse response) throws IOException {
        try {
            response.setContentLength(0);
            response.flushBuffer();
        } finally {
            life.end();
        }
    }
}
