// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The attachment screens of the console: the settings page with the place of the new files and the size of the manifest, the
 * choice of the place and of the size, the detail of one attachment, and the download of one file. The places and the policy exist
 * only when the attachments are configured; without them the screens say so and nothing changes. The settings page reads no
 * attachment file: the check of the stored files is the command {@code attachments-check} of the server. The
 * download is not a transaction: the file is streamed, decrypted, to what the console gives it ({@link Delivery}), and the
 * database is read in short reads before it. Nothing it returns holds a storage key or a path.
 */
@Component
@RequiredArgsConstructor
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
    private final ObjectProvider<AttachmentLocations> locations;
    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;
    private final PageSessions pageSessions;

    /**
     * The settings page: the place of the new files, the places that may be chosen (the place in use first, then the prepared
     * directories and the places made on the page, each once, as text), the folder a new place is made in (with its separator, as
     * the page puts it before the name), and the size limit of the manifest. {@code configured} is false when the installation has
     * neither (no attachments). No attachment file is read.
     */
    public PageModel settings() {
        Map<String, Object> model = new LinkedHashMap<>();
        AttachmentLocations storage = locations.getIfAvailable();
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        model.put("configured", storage != null || policy != null);
        if (storage != null) {
            String active = storage.activePath();
            model.put("storagePath", active);
            model.put("storageShown", storage.shown());
            model.put("storagePaths", Stream.concat(Stream.of(active), Stream.concat(storage.availablePaths().stream(),
                    storage.createdPaths().stream()).map(Path::toString)).distinct().toList());
            Path folder = storage.locationsFolder();
            model.put("locationsPrefix", folder + folder.getFileSystem().getSeparator());
        }
        if (policy != null) {
            model.put("manifestLimit", policy.manifestLimitKiB());
            model.put("limitShown", policy.shown());
            model.put("minManifestLimit", AttachmentUploadPolicy.MIN_MANIFEST_KIB);
            model.put("maxManifestLimit", AttachmentUploadPolicy.MAX_MANIFEST_KIB);
        }
        return PageModel.of(model);
    }

    /**
     * Selects the place of the new files as the owner; {@code UNAVAILABLE} when the attachments are not configured. {@code shown}
     * is the fingerprint of the place that the page showed; {@code failure} gets the page that keeps it.
     */
    public Change selectStorage(String directory, @Nullable String shown, OwnerIdentity owner, FailurePage<PageModel> failure) {
        failure.show(() -> refused("rejectedStorageShown", shown, "storageRejectedPath", directory));
        AttachmentLocations storage = locations.getIfAvailable();
        return storage == null ? Change.UNAVAILABLE : storage.select(directory, shown, owner);
    }

    /**
     * Makes a place for new files by its name as the owner; {@code UNAVAILABLE} when the attachments are not configured.
     * {@code shown} is as for {@link #selectStorage}.
     */
    public Change createStorage(@Nullable String name, @Nullable String shown, OwnerIdentity owner, FailurePage<PageModel> failure) {
        failure.show(() -> refused("rejectedStorageShown", shown, "storageRejectedName", name));
        AttachmentLocations storage = locations.getIfAvailable();
        return storage == null ? Change.UNAVAILABLE : storage.create(name, shown, owner);
    }

    /**
     * Sets the size limit of the manifest as the owner; true when it was set (or already was). {@code shown} is the fingerprint of
     * the limit that the page showed; {@code failure} gets the page that keeps it.
     */
    public boolean setUploadLimit(@Nullable Integer manifestLimit, @Nullable String shown, OwnerIdentity owner,
            FailurePage<PageModel> failure) {
        failure.show(() -> refused("rejectedLimitShown", shown, "rejectedManifestLimit", manifestLimit));
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        return policy != null && policy.setManifestLimitKiB(manifestLimit, shown, owner);
    }

    /** The settings page after a refusal: with the fingerprint that the form carried and the value as it was typed. */
    private PageModel refused(String shownKey, @Nullable String shown, String typedKey, @Nullable Object typed) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(settings().attributes());
        model.put(shownKey, shown);
        model.put(typedKey, typed);
        return PageModel.of(model);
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

    /** One file of an attachment in the viewer, with the sessions that name who uploaded it. */
    public PageModel view(String id, int seq) {
        AttachmentPanels.Panel attachment = panels.view(id, seq);
        boolean named = attachment.state() != AttachmentPanels.State.NOT_FOUND;
        return new PageModel(Map.of("attachment", attachment), named ? pageSessions.of(Stream.of(attachment.uploadedBy())) : null);
    }

    /**
     * Streams an image of the viewer, decrypted, to the delivery that {@code shown} makes for its media type.
     *
     * @throws org.veridger.domain.error.LookupException ARTIFACT_NOT_FOUND when there is no such file or it is no such image
     * @throws IOException as {@link #download}
     */
    public void image(String id, int seq, Function<String, Delivery> shown) throws IOException {
        download(id, seq, shown.apply(panels.imageType(id, seq)));
    }

    /**
     * Streams one file of an attachment, decrypted, to {@code delivery}; the file index is the first file when absent.
     *
     * @throws org.veridger.domain.error.LookupException ARTIFACT_NOT_FOUND when the id is no attachment, the file index is missing,
     *     or the attachments are not configured
     * @throws IOException when the stream cannot be written or the decrypted size does not match the recorded size
     */
    public void download(String id, @Nullable Integer seq, Delivery delivery) throws IOException {
        AttachmentPanels.Download download = panels.download(id, seq == null ? 0 : seq);
        panels.copy(download, delivery.open(download.fileName(), download.sizeBytes()));
    }
}
