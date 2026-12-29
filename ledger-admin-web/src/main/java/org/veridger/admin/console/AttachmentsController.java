// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DeliverableScreens;
import org.veridger.application.admin.PageModel;
import org.veridger.application.attachment.AttachmentConsole;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The attachments of the console (read only): their details, the viewer of one file, and the download. They are pages of the
 * console like the others: the security chain lets only the signed-in owner reach them. A download is the decrypted file, always sent
 * as {@code application/octet-stream} with {@code Content-Disposition: attachment} and {@code nosniff}, so a browser saves it and never
 * renders it. The viewer shows a text escaped and an image under one of the image types that it knows. No path and no storage key is
 * in the URL, the headers or the log.
 */
@Controller
@RequiredArgsConstructor
public class AttachmentsController {

    /** How many deliverables of one bundle of files the details page names. */
    private static final int MAX_OWNERS = 5;

    private final AttachmentConsole attachments;
    private final DeliverableScreens deliverables;
    private final Pages pages;

    /** The attachment settings: where new uploads go and the size limit of their file list (no attachment file is read). */
    @GetMapping("/attachments")
    ModelAndView settings() {
        return pages.page("attachments", attachments.settings());
    }

    @PostMapping("/attachments/storage")
    String selectStorage(@RequestParam("directory") String directory,
            @RequestParam(name = "shown", required = false) String shown, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        Change result = attachments.selectStorage(directory, shown, owner, pages.failure(request, "attachments"));
        flash.addFlashAttribute("storageMessage", FlashKeys.storageChoice(result));
        flash.addFlashAttribute("storageSaved", FlashKeys.storageSaved(result));
        flash.addFlashAttribute("storageForm", FlashKeys.STORAGE_SELECT_FORM);
        flash.addFlashAttribute("storageRejectedPath", FlashKeys.rejectedPlace(result, directory));
        flash.addFlashAttribute("rejectedStorageShown", FlashKeys.rejectedShown(FlashKeys.storageSaved(result), shown));
        return FlashKeys.attachmentsAt(FlashKeys.storageSaved(result), "attachment-storage-select-message",
                "attachment-storage-path");
    }

    /**
     * Makes a new place for new uploads by its name alone, below the folder that the installation provides for it; the
     * server makes the folder when the next upload begins, and no restart is needed. A refused name is shown again in its input.
     */
    @PostMapping("/attachments/storage/new")
    String createStorage(@RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "shown", required = false) String shown, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        Change result = attachments.createStorage(name, shown, owner, pages.failure(request, "attachments"));
        flash.addFlashAttribute("storageMessage", FlashKeys.storageCreation(result));
        flash.addFlashAttribute("storageSaved", FlashKeys.storageSaved(result));
        flash.addFlashAttribute("storageForm", FlashKeys.STORAGE_CREATE_FORM);
        flash.addFlashAttribute("storageRejectedName", FlashKeys.rejectedPlace(result, name));
        flash.addFlashAttribute("rejectedStorageShown", FlashKeys.rejectedShown(FlashKeys.storageSaved(result), shown));
        return FlashKeys.attachmentsAt(FlashKeys.storageSaved(result), "attachment-storage-new-message",
                "attachment-storage-name");
    }

    @PostMapping("/attachments/upload-limit")
    String setUploadLimit(@RequestParam(name = "manifestLimit", required = false) Integer manifestLimit,
            @RequestParam(name = "shown", required = false) String shown, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        boolean saved = attachments.setUploadLimit(manifestLimit, shown, owner, pages.failure(request, "attachments"));
        flash.addFlashAttribute("uploadLimitSaved", saved);
        flash.addFlashAttribute("rejectedManifestLimit", FlashKeys.rejectedLimit(saved, manifestLimit));
        flash.addFlashAttribute("rejectedLimitShown", FlashKeys.rejectedShown(saved, shown));
        return FlashKeys.attachmentsAt(saved, "attachment-limit-message", "attachment-manifest-limit");
    }

    @GetMapping(value = "/attachments/{id}/details", headers = "X-Veridger-Partial=1")
    ModelAndView detailsFragment(@PathVariable("id") String id,
            @RequestParam(name = "preview", defaultValue = "true") boolean preview) {
        return pages.page("attachment-details", attachments.details(AttachmentRequests.attachmentId(id), preview));
    }

    @GetMapping("/attachments/{id}/details")
    ModelAndView detailsPage(@PathVariable("id") String id,
            @RequestParam(name = "preview", defaultValue = "true") boolean preview) {
        String attachmentId = AttachmentRequests.attachmentId(id);
        // the page says which deliverables the files belong to, so the reader can tell what is open and go back to it
        Map<String, @Nullable Object> model = new LinkedHashMap<>(attachments.details(attachmentId, preview).attributes());
        model.put("owners", deliverables.ofAttachment(attachmentId, MAX_OWNERS));
        return pages.page("attachment-details-page", PageModel.of(model));
    }

    @GetMapping("/attachments/{id}/download")
    void download(@PathVariable("id") String id,
            @RequestParam(name = "seq", required = false) Integer seq,
            HttpServletResponse response) throws IOException {
        attachments.download(id, seq, ResponseDelivery.toSave(response));
    }

    @GetMapping(value = "/attachments/{id}/view", headers = "X-Veridger-Partial=1")
    ModelAndView viewFragment(@PathVariable("id") String id, @RequestParam(name = "seq", defaultValue = "0") int seq) {
        return pages.page("attachment-viewer", attachments.view(AttachmentRequests.attachmentId(id), seq));
    }

    @GetMapping("/attachments/{id}/view")
    ModelAndView viewPage(@PathVariable("id") String id, @RequestParam(name = "seq", defaultValue = "0") int seq) {
        return pages.page("attachment-viewer-page", attachments.view(AttachmentRequests.attachmentId(id), seq));
    }

    /** The pixels of an image of the viewer. */
    @GetMapping("/attachments/{id}/image")
    void image(@PathVariable("id") String id, @RequestParam(name = "seq", defaultValue = "0") int seq,
            HttpServletResponse response) throws IOException {
        attachments.image(AttachmentRequests.attachmentId(id), seq,
                type -> ResponseDelivery.toShow(response, MediaType.parseMediaType(type)));
    }
}
