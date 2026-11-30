// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.veridger.application.attachment.AttachmentLocations;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.server.ResponseStatusException;

/**
 * The download of an attachment through the application (read only). It is a page of the console like the others: the security
 * chain lets only the signed-in owner reach it. The body is the decrypted file, always sent as {@code application/octet-stream}
 * with {@code Content-Disposition: attachment} and {@code nosniff}, so a browser saves it and never renders it. No path and no
 * storage key is in the URL, the headers or the log.
 */
@Controller
public class AttachmentsController {

    private final AttachmentPanels panels;
    private final AttachmentHealth health;
    private final SessionNames sessionNames;
    private final ObjectProvider<AttachmentLocations> locations;
    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;

    public AttachmentsController(AttachmentPanels panels, AttachmentHealth health,
            ObjectProvider<AttachmentLocations> locations, ObjectProvider<AttachmentUploadPolicy> uploadPolicy,
            SessionNames sessionNames) {
        this.panels = panels;
        this.health = health;
        this.locations = locations;
        this.uploadPolicy = uploadPolicy;
        this.sessionNames = sessionNames;
    }

    /** The health of the attachments: the read-only result of the attachment check (nothing is moved). */
    @GetMapping("/attachments")
    String health(Model model) {
        model.addAttribute("health", health.health());
        AttachmentLocations storage = locations.getIfAvailable();
        if (storage != null) {
            model.addAttribute("storagePath", storage.activePath());
            model.addAttribute("storagePaths", Stream.concat(storage.availablePaths().stream(),
                    storage.createdPaths().stream()).distinct().toList());
            model.addAttribute("locationsFolder", storage.locationsFolder());
        }
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        if (policy != null) {
            model.addAttribute("manifestLimit", policy.manifestLimitKiB());
            model.addAttribute("minManifestLimit", AttachmentUploadPolicy.MIN_MANIFEST_KIB);
            model.addAttribute("maxManifestLimit", AttachmentUploadPolicy.MAX_MANIFEST_KIB);
        }
        return "attachments";
    }

    @PostMapping("/attachments/storage")
    String selectStorage(@RequestParam("directory") String directory, OwnerIdentity owner, RedirectAttributes flash) {
        AttachmentLocations storage = locations.getIfAvailable();
        AttachmentLocations.Change result = storage == null
                ? AttachmentLocations.Change.UNAVAILABLE : storage.select(directory, owner);
        flash.addFlashAttribute("storageMessage", "attachments.storage." + result.name().toLowerCase(Locale.ROOT));
        flash.addFlashAttribute("storageSaved", result == AttachmentLocations.Change.SAVED
                || result == AttachmentLocations.Change.UNCHANGED);
        return "redirect:/attachments";
    }

    /**
     * Makes a new place for new uploads by its name alone, below the folder that the installation provides for it; the
     * server makes the folder when the next upload begins, and no restart is needed.
     */
    @PostMapping("/attachments/storage/new")
    String createStorage(@RequestParam(name = "name", required = false) String name, OwnerIdentity owner,
            RedirectAttributes flash) {
        AttachmentLocations storage = locations.getIfAvailable();
        AttachmentLocations.Change result = storage == null
                ? AttachmentLocations.Change.UNAVAILABLE : storage.create(name, owner);
        flash.addFlashAttribute("storageMessage", result == AttachmentLocations.Change.SAVED
                ? "attachments.storage.created" : "attachments.storage." + result.name().toLowerCase(Locale.ROOT));
        flash.addFlashAttribute("storageSaved", result == AttachmentLocations.Change.SAVED
                || result == AttachmentLocations.Change.UNCHANGED);
        return "redirect:/attachments";
    }

    @PostMapping("/attachments/upload-limit")
    String setUploadLimit(@RequestParam(name = "manifestLimit", required = false) Integer manifestLimit,
            OwnerIdentity owner, RedirectAttributes flash) {
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        boolean saved = policy != null && policy.setManifestLimitKiB(manifestLimit, owner);
        flash.addFlashAttribute("uploadLimitSaved", saved);
        return "redirect:/attachments";
    }

    @GetMapping("/attachments/{id}/details")
    String details(@PathVariable("id") String id,
            @RequestParam(name = "preview", defaultValue = "true") boolean preview, Model model) {
        try {
            UUID.fromString(id);
        } catch (IllegalArgumentException invalidId) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found", invalidId);
        }
        AttachmentPanels.Panel attachment = panels.panel(id, preview);
        if (preview && attachment.state() != AttachmentPanels.State.NOT_FOUND) {
            sessionNames.loadFor(Stream.of(attachment.uploadedBy()));
        }
        model.addAttribute("attachment", attachment);
        model.addAttribute("preview", preview);
        return "attachment-details";
    }

    @GetMapping("/attachments/{id}/download")
    void download(@PathVariable("id") String id,
            @RequestParam(name = "seq", required = false) Integer seq,
            HttpServletResponse response) throws IOException {
        int fileSeq = seq == null ? 0 : seq;
        AttachmentPanels.Download download = panels.download(id, fileSeq);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(download.sizeBytes());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(download.fileName(), StandardCharsets.UTF_8).build().toString());
        response.setHeader("X-Content-Type-Options", "nosniff");
        panels.copy(download, response.getOutputStream());
    }
}
