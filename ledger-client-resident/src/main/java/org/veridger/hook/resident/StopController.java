// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /stop}: the program ends. The end waits for the requests that are being answered, so the client that asked gets its
 * answer. A newer client of another build asks this to replace the program; the owner can ask it with
 * {@code java -jar ledger-client-hook.jar stop}.
 */
@RestController
@RequiredArgsConstructor
final class StopController {

    private final ResidentLife life;

    @PostMapping("/stop")
    void stop() {
        life.end();
    }
}
