// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.veridger.application.attachment.AttachmentConsole;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The download of an attachment through the application (read only). It is a page of the console like the others: the security
 * chain lets only the signed-in owner reach it. The body is the decrypted file, always sent as {@code application/octet-stream}
 * with {@code Content-Disposition: attachment} and {@code nosniff}, so a browser saves it and never renders it. No path and no
 * storage key is in the URL, the headers or the log.
 */
@Controller
public class AttachmentsController {

    private final AttachmentConsole attachments;
    private final Pages pages;

    public AttachmentsController(AttachmentConsole attachments, Pages pages) {
        this.attachments = attachments;
        this.pages = pages;
    }

    /** The attachment settings: where new uploads go and the size limit of their file list (no attachment file is read). */
    @GetMapping("/attachments")
    String settings(Model model) {
        pages.fill(model, attachments.settings());
        return "attachments";
    }

    @PostMapping("/attachments/storage")
    String selectStorage(@RequestParam("directory") String directory, OwnerIdentity owner, RedirectAttributes flash) {
        Change result = attachments.selectStorage(directory, owner);
        flash.addFlashAttribute("storageMessage", FlashKeys.storageChoice(result));
        flash.addFlashAttribute("storageSaved", FlashKeys.storageSaved(result));
        flash.addFlashAttribute("storageForm", FlashKeys.STORAGE_SELECT_FORM);
        return FlashKeys.attachmentsAt(FlashKeys.storageSaved(result), "attachment-storage-select-message",
                "attachment-storage-path");
    }

    /**
     * Makes a new place for new uploads by its name alone, below the folder that the installation provides for it; the
     * server makes the folder when the next upload begins, and no restart is needed. A refused name is shown again in its input.
     */
    @PostMapping("/attachments/storage/new")
    String createStorage(@RequestParam(name = "name", required = false) String name, OwnerIdentity owner,
            RedirectAttributes flash) {
        Change result = attachments.createStorage(name, owner);
        flash.addFlashAttribute("storageMessage", FlashKeys.storageCreation(result));
        flash.addFlashAttribute("storageSaved", FlashKeys.storageSaved(result));
        flash.addFlashAttribute("storageForm", FlashKeys.STORAGE_CREATE_FORM);
        flash.addFlashAttribute("storageRejectedName", FlashKeys.rejectedName(result, name));
        return FlashKeys.attachmentsAt(FlashKeys.storageSaved(result), "attachment-storage-new-message",
                "attachment-storage-name");
    }

    @PostMapping("/attachments/upload-limit")
    String setUploadLimit(@RequestParam(name = "manifestLimit", required = false) Integer manifestLimit,
            OwnerIdentity owner, RedirectAttributes flash) {
        boolean saved = attachments.setUploadLimit(manifestLimit, owner);
        flash.addFlashAttribute("uploadLimitSaved", saved);
        flash.addFlashAttribute("rejectedManifestLimit", FlashKeys.rejectedLimit(saved, manifestLimit));
        return FlashKeys.attachmentsAt(saved, "attachment-limit-message", "attachment-manifest-limit");
    }

    @GetMapping(value = "/attachments/{id}/details", headers = "X-Veridger-Partial=1")
    String detailsFragment(@PathVariable("id") String id,
            @RequestParam(name = "preview", defaultValue = "true") boolean preview, Model model) {
        pages.fill(model, attachments.details(AttachmentRequests.attachmentId(id), preview));
        return "attachment-details";
    }

    @GetMapping("/attachments/{id}/details")
    String detailsPage(@PathVariable("id") String id,
            @RequestParam(name = "preview", defaultValue = "true") boolean preview, Model model) {
        pages.fill(model, attachments.details(AttachmentRequests.attachmentId(id), preview));
        return "attachment-details-page";
    }

    @GetMapping("/attachments/{id}/download")
    void download(@PathVariable("id") String id,
            @RequestParam(name = "seq", required = false) Integer seq,
            HttpServletResponse response) throws IOException {
        attachments.download(id, seq, new ResponseDelivery(response));
    }
}
