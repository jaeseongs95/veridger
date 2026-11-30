// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The attachment screens of the console: the health of the attachments with the place of the new files and the size of the
 * manifest, the choice of the place and of the size, the detail of one attachment, and the download of one file. The places, the
 * policy and the check exist only when the attachments are configured; without them the screens say so and nothing changes. The
 * download is not a transaction: the file is streamed, decrypted, to what the console gives it ({@link Delivery}), and the
 * database is read in short reads before it. Nothing it returns holds a storage key or a path.
 */
@Component
public class AttachmentConsole {

    /** Where the download goes: the console opens the answer when it knows the name and the size of the file. */
    public interface Delivery {

        /**
         * @param fileName the name the person saves the file as
         * @param sizeBytes the size of the file
         * @return the stream the body is written to
         * @throws IOException when the answer cannot be opened
         */
        OutputStream open(String fileName, long sizeBytes) throws IOException;
    }

    private final AttachmentPanels panels;
    private final AttachmentHealth health;
    private final ObjectProvider<AttachmentLocations> locations;
    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;
    private final PageSessions pageSessions;

    public AttachmentConsole(AttachmentPanels panels, AttachmentHealth health,
            ObjectProvider<AttachmentLocations> locations, ObjectProvider<AttachmentUploadPolicy> uploadPolicy,
            PageSessions pageSessions) {
        this.panels = panels;
        this.health = health;
        this.locations = locations;
        this.uploadPolicy = uploadPolicy;
        this.pageSessions = pageSessions;
    }

    /** The health of the attachments: the read-only result of the attachment check (nothing is moved), the places and the policy. */
    public PageModel health() {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("health", health.health());
        AttachmentLocations storage = locations.getIfAvailable();
        if (storage != null) {
            model.put("storagePath", storage.activePath());
            model.put("storagePaths", Stream.concat(storage.availablePaths().stream(),
                    storage.createdPaths().stream()).distinct().toList());
            model.put("locationsFolder", storage.locationsFolder());
        }
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        if (policy != null) {
            model.put("manifestLimit", policy.manifestLimitKiB());
            model.put("minManifestLimit", AttachmentUploadPolicy.MIN_MANIFEST_KIB);
            model.put("maxManifestLimit", AttachmentUploadPolicy.MAX_MANIFEST_KIB);
        }
        return PageModel.of(model);
    }

    /** Selects the place of the new files as the owner; {@code UNAVAILABLE} when the attachments are not configured. */
    public Change selectStorage(String directory, OwnerIdentity owner) {
        AttachmentLocations storage = locations.getIfAvailable();
        return storage == null ? Change.UNAVAILABLE : storage.select(directory, owner);
    }

    /** Makes a place for new files by its name as the owner; {@code UNAVAILABLE} when the attachments are not configured. */
    public Change createStorage(String name, OwnerIdentity owner) {
        AttachmentLocations storage = locations.getIfAvailable();
        return storage == null ? Change.UNAVAILABLE : storage.create(name, owner);
    }

    /** Sets the size limit of the manifest as the owner; true when it was set (or already was). */
    public boolean setUploadLimit(Integer manifestLimit, OwnerIdentity owner) {
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        return policy != null && policy.setManifestLimitKiB(manifestLimit, owner);
    }

    /**
     * The detail of one attachment: its panel and, when the preview is asked for, the sessions that name who uploaded it (an unknown
     * id gives a panel that says not found).
     */
    public PageModel details(String id, boolean preview) {
        AttachmentPanels.Panel attachment = panels.panel(id, preview);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("attachment", attachment);
        model.put("preview", preview);
        boolean named = preview && attachment.state() != AttachmentPanels.State.NOT_FOUND;
        return new PageModel(model, named ? pageSessions.of(Stream.of(attachment.uploadedBy())) : null);
    }

    /**
     * Streams one file of an attachment, decrypted, to {@code delivery}; the file index is the first file when absent.
     *
     * @throws org.veridger.domain.error.LookupException ARTIFACT_NOT_FOUND when the id is no attachment, the file index is missing,
     *     or the attachments are not configured
     * @throws IOException when the stream cannot be written or the decrypted size does not match the recorded size
     */
    public void download(String id, Integer seq, Delivery delivery) throws IOException {
        AttachmentPanels.Download download = panels.download(id, seq == null ? 0 : seq);
        panels.copy(download, delivery.open(download.fileName(), download.sizeBytes()));
    }
}
