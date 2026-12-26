// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** What the update page shows after the owner asked for an update: the sentence of the answer, as accepted or as refused. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class UpdateMessages {

    static void after(RedirectAttributes flash, UpdateService.ApplyResult result) {
        if (result.accepted()) {
            flash.addFlashAttribute("flashKey", result.flashKey());
        } else {
            flash.addFlashAttribute("updateErrorKey", result.flashKey());
        }
    }
}
