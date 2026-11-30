// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Locale;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The message a page of the console shows after an operation, chosen from what the operation answered. The choice is of
 * presentation (which sentence tells the owner what happened); whether the operation did anything, and what, is the answer of the
 * service. The handler of the operation calls these after its one call of the service.
 */
final class FlashKeys {

    private FlashKeys() {
    }

    /** What a synchronization of the scopes of a session did: nothing, or something. */
    static String grantSync(SyncResult result) {
        return result.added() == 0 && result.revoked() == 0 ? "flash.grantUnchanged" : "flash.grantSynced";
    }

    /** The sentence of the choice of the place of the new attachment files. */
    static String storageChoice(Change result) {
        return "attachments.storage." + result.name().toLowerCase(Locale.ROOT);
    }

    /** The sentence of the making of a place for new attachment files by its name. */
    static String storageCreation(Change result) {
        return result == Change.SAVED ? "attachments.storage.created" : storageChoice(result);
    }

    /** Whether a choice or a creation of a place left the place saved (it was saved, or it was the place already). */
    static boolean storageSaved(Change result) {
        return result == Change.SAVED || result == Change.UNCHANGED;
    }

    /** The sentence after the archiving or the restoring of a milestone. */
    static String milestone(boolean archive) {
        return archive ? "flash.milestoneArchived" : "flash.milestoneRestored";
    }

    /** What the list of criteria needs to show the milestone again: its version when one narrowed the list, and the archive when it was restored. */
    static void milestoneReturn(RedirectAttributes flash, String projectVersion, boolean archive) {
        if (StringUtils.hasText(projectVersion)) {
            flash.addAttribute("projectVersion", projectVersion);
        }
        if (!archive) {
            flash.addAttribute("archived", true);
        }
    }
}
