// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Locale;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.attachment.AttachmentLocations.Change;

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
}
