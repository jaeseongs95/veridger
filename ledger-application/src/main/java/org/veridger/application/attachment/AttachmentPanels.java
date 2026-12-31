// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.value.VisibleText;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * What the owner sees of an attachment: in the history attachment dialog the metadata and, for a text attachment, the first 256 KiB
 * as text (the page shows it escaped, read only); every other attachment is offered as a download that this class streams from
 * {@link AttachmentStore} page by page, decrypted, without holding the file in memory. The attachment beans exist only when
 * {@code ledger.attachments.directory} is set; without them every panel says so and the download is 404. Nothing here, and nothing
 * it returns, holds a storage key or a path: the page and the headers carry the attachment id and the metadata only.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class AttachmentPanels {

    private static final Pattern UUID_PATTERN = Pattern
            .compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** The text shown on a page is at most this many bytes of the file (the size of one chunk of the upload tools). */
    static final int TEXT_BYTES = AttachmentProperties.CHUNK_BYTES;

    /** The images that the viewer shows: pixels alone, which no browser runs as a page or a script. */
    private static final Set<String> IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");

    /** The control characters that a text such as the output of a program has. */
    private static final String CONTROLS_OF_TEXT = "\t\n\r\f\u001b";

    /** How the page presents an attachment. */
    public enum State {
        /** A text attachment, its text shown escaped and read only. */
        TEXT,
        /** An image that the viewer shows. */
        IMAGE,
        /** Any other attachment (or text that is not valid UTF-8): a download link. */
        DOWNLOAD,
        /** The attachments are not configured on this installation: no content. */
        NOT_CONFIGURED,
        /** The file is missing or does not pass its checks. */
        UNAVAILABLE,
        /** The history row names an attachment that has no row. */
        NOT_FOUND
    }

    /** One file inside an attachment bundle as the page shows it; {@code text} is empty unless the state is TEXT. */
    public record FilePanel(int seq, State state, String fileName, String mediaType, long sizeBytes, String sha256,
            String text, boolean truncated) {

        public boolean isText() {
            return state == State.TEXT;
        }

        public boolean isDownload() {
            return state == State.DOWNLOAD || state == State.TEXT || state == State.IMAGE;
        }
    }

    /** One attachment bundle as the page shows it. */
    public record Panel(String id, State state, String uploadedBy, @Nullable Instant uploadedAt, List<FilePanel> files) {
    }

    /** What a download needs; the place of the file stays inside. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Download {

        private final AttachmentFile file;
        private final AttachmentStorage storage;

        public String fileName() {
            return file.fileName();
        }

        public long sizeBytes() {
            return file.sizeBytes();
        }
    }

    private final AttachmentReadService read;
    private final ObjectProvider<AttachmentStore> stores;

    /** True when the attachments are configured on this installation. */
    public boolean configured() {
        return stores.getIfAvailable() != null;
    }

    public List<AttachmentFile> downloadableFiles(String attachmentId) {
        return configured() ? read.filesOf(attachmentId) : List.of();
    }

    /** Preloads downloadable file metadata for many bundles in a single batched query when attachments are enabled. */
    public Map<String, List<AttachmentFile>> downloadableFilesByAttachment(
            @Nullable Collection<String> attachmentIds) {
        if (!configured() || attachmentIds == null || attachmentIds.isEmpty()) {
            return Map.of();
        }
        return read.filesOfAll(attachmentIds);
    }

    /** When the files of each bundle were kept, for a list of them; empty without attachments. */
    public Map<String, Instant> uploadTimes(Collection<String> attachmentIds) {
        return configured() ? read.createdTimes(attachmentIds) : Map.of();
    }

    /** Load one bundle. The download chooser needs only file metadata. */
    public Panel panel(String attachmentId, boolean preview) {
        return read.find(attachmentId).map(attachment -> panel(attachment, stores.getIfAvailable(), preview))
                .orElseGet(() -> new Panel(attachmentId, State.NOT_FOUND, "", null, List.of()));
    }

    /**
     * One file for the viewer. Computers name the type of a log or a source differently or not at all, so a file whose bytes read
     * as text is shown as text, whatever its type says; an attachment or a file that does not exist is said to be not found.
     */
    public Panel view(String attachmentId, int seq) {
        AttachmentStore store = stores.getIfAvailable();
        return read.find(attachmentId).flatMap(attachment -> read.fileAt(attachmentId, seq).map(file -> {
            AttachmentStorage storage = store == null ? null : read.currentStorage(attachmentId, seq).orElse(null);
            FilePanel panel = viewed(filePanel(attachmentId, file, store, storage, false), attachmentId, file, store, storage);
            return new Panel(attachmentId, panel.state(), attachment.createdBy().value(), attachment.createdAt(), List.of(panel));
        })).orElseGet(() -> new Panel(attachmentId, State.NOT_FOUND, "", null, List.of()));
    }

    private FilePanel viewed(FilePanel unread, String attachmentId, AttachmentFile file, @Nullable AttachmentStore store,
            @Nullable AttachmentStorage storage) {
        if (store == null || storage == null) {
            return unread;
        }
        if (IMAGE_TYPES.contains(baseType(file.mediaType()))) {
            return ofFile(file, State.IMAGE, "", false);
        }
        FilePanel panel = text(attachmentId, file, store, storage);
        boolean readable = isText(file.mediaType())
                || panel.text().chars().allMatch(c -> c >= ' ' || CONTROLS_OF_TEXT.indexOf(c) >= 0);
        return readable ? panel : unread;
    }

    /**
     * The type under which the viewer shows the file.
     *
     * @throws LookupException ARTIFACT_NOT_FOUND when there is no such file or it is no image that the viewer shows
     */
    public String imageType(String attachmentId, int seq) {
        return read.fileAt(attachmentId, seq).map(file -> baseType(file.mediaType())).filter(IMAGE_TYPES::contains)
                .orElseThrow(() -> notFound(attachmentId));
    }

    private Panel panel(Attachment attachment, @Nullable AttachmentStore store, boolean preview) {
        List<AttachmentFile> bundleFiles = read.filesOf(attachment.id());
        if (bundleFiles.isEmpty()) {
            State fallback = store == null ? State.NOT_CONFIGURED : State.UNAVAILABLE;
            return new Panel(attachment.id(), fallback, attachment.createdBy().value(), attachment.createdAt(),
                    List.of());
        }
        Map<Integer, AttachmentStorage> storagesBySeq = store == null
                ? Map.of()
                : read.currentStoragesOf(attachment.id());
        // of several files the page shows a list, and reads the text of one when it is opened (view)
        boolean one = bundleFiles.size() == 1;
        List<FilePanel> panels = new ArrayList<>(bundleFiles.size());
        for (AttachmentFile file : bundleFiles) {
            FilePanel panel = filePanel(attachment.id(), file, store, storagesBySeq.get(file.seq()), preview && one);
            panels.add(preview && !one && panel.state() == State.DOWNLOAD && isText(file.mediaType())
                    ? ofFile(file, State.TEXT, "", false) : panel);
        }
        State overall = panels.stream()
                .map(FilePanel::state)
                .filter(s -> s == State.TEXT || s == State.DOWNLOAD)
                .findFirst()
                .orElse(panels.getFirst().state());
        return new Panel(attachment.id(), overall, attachment.createdBy().value(), attachment.createdAt(),
                List.copyOf(panels));
    }

    private FilePanel filePanel(String attachmentId, AttachmentFile file, @Nullable AttachmentStore store,
            @Nullable AttachmentStorage storage, boolean preview) {
        if (store == null) {
            return ofFile(file, State.NOT_CONFIGURED, "", false);
        }
        if (storage == null) {
            return ofFile(file, State.UNAVAILABLE, "", false);
        }
        return preview ? content(attachmentId, file, store, storage) : ofFile(file, State.DOWNLOAD, "", false);
    }

    private static FilePanel content(String attachmentId, AttachmentFile file, AttachmentStore store, AttachmentStorage storage) {
        if (!isText(file.mediaType())) {
            return ofFile(file, State.DOWNLOAD, "", false);
        }
        return text(attachmentId, file, store, storage);
    }

    /** The first part of the file as text, or its download when it is not valid UTF-8. */
    private static FilePanel text(String attachmentId, AttachmentFile file, AttachmentStore store, AttachmentStorage storage) {
        if (file.sizeBytes() == 0) {
            return ofFile(file, State.TEXT, "", false);
        }
        boolean cut = file.sizeBytes() > TEXT_BYTES;
        try {
            AttachmentStore.Page page = store.at(storage.storageDirectory()).read(storage.storageKey(), storage.keyId(), 0,
                    (int) Math.min(file.sizeBytes(), TEXT_BYTES));
            return decode(page.data(), cut).map(text -> ofFile(file, State.TEXT, text, cut))
                    .orElseGet(() -> ofFile(file, State.DOWNLOAD, "", false));
        } catch (InfrastructureException damaged) {
            LOG.warn("The attachment {} seq {} cannot be read: {}", attachmentId, file.seq(), damaged.code());
            return ofFile(file, State.UNAVAILABLE, "", false);
        }
    }

    private static FilePanel ofFile(AttachmentFile file, State state, String text, boolean truncated) {
        return new FilePanel(file.seq(), state, file.fileName(), file.mediaType(), file.sizeBytes(),
                file.contentSha256().hex(), text, truncated);
    }

    /** text/* and application/json (a parameter such as a charset does not matter). */
    static boolean isText(String mediaType) {
        String base = baseType(mediaType);
        return base.startsWith("text/") || "application/json".equals(base);
    }

    /** The type without its parameters, in lower case. */
    private static String baseType(String mediaType) {
        return VisibleText.stripEdges(mediaType.split(";", 2)[0]).toLowerCase(Locale.ROOT);
    }

    /**
     * Strict UTF-8: empty when the bytes are not valid. For a file that was cut at the limit a character that the cut split (up to
     * three bytes at the end) is dropped.
     */
    private static Optional<String> decode(byte[] bytes, boolean cut) {
        int drop = cut ? 4 : 1;
        for (int i = 0; i < drop; i++) {
            try {
                return Optional.of(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(Arrays.copyOf(bytes, bytes.length - i))).toString());
            } catch (CharacterCodingException notUtf8) {
                LOG.debug("The cut {} of the text is not valid UTF-8", i);
            }
        }
        return Optional.empty();
    }

    /**
     * The attachment file to download.
     *
     * @throws LookupException ARTIFACT_NOT_FOUND when the id is no attachment, when the file index is missing, or when attachments are not configured
     */
    public Download download(@Nullable String attachmentId, int seq) {
        if (stores.getIfAvailable() == null || seq < 0 || attachmentId == null
                || !UUID_PATTERN.matcher(attachmentId).matches()) {
            throw notFound(attachmentId == null ? "" : attachmentId);
        }
        read.find(attachmentId).orElseThrow(() -> notFound(attachmentId));
        AttachmentFile file = read.fileAt(attachmentId, seq).orElseThrow(() -> notFound(attachmentId));
        AttachmentStorage storage = read.currentStorage(attachmentId, seq).orElseThrow(() -> notFound(attachmentId));
        return new Download(file, storage);
    }

    /**
     * Streams the decrypted body to {@code out} in a single linear pass over one open file channel (every segment tag
     * and the trailing end mark are verified, so a damaged file fails immediately rather than writing wrong bytes).
     *
     * @throws IOException when the stream cannot be written or the decrypted size does not match the recorded size
     */
    public void copy(Download download, OutputStream out) throws IOException {
        AttachmentStore store = stores.getIfAvailable();
        if (store == null) {
            throw notFound(download.file.attachmentId());
        }
        long size = download.file.sizeBytes();
        long written = store.at(download.storage.storageDirectory())
                .stream(download.storage.storageKey(), download.storage.keyId(), out);
        if (written != size) {
            throw new IOException("the attachment " + download.file.attachmentId() + " ended early");
        }
    }

    private static LookupException notFound(String attachmentId) {
        return new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of(attachmentId));
    }
}
