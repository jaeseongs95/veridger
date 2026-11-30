// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** What the update page shows after the owner asked for an update: the sentence of the answer, as accepted or as refused. */
final class UpdateMessages {

    private UpdateMessages() {
    }

    static void after(RedirectAttributes flash, UpdateService.ApplyResult result) {
        if (result.accepted()) {
            flash.addFlashAttribute("flashKey", result.flashKey());
        } else {
            flash.addFlashAttribute("updateErrorKey", result.flashKey());
        }
    }
}
