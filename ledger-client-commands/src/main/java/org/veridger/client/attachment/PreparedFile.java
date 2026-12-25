// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.PlainFile;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.TransferLimits;

/**
 * Measures one local regular file in a single streaming pass before upload ({@code attachments-prepare}), producing the
 * four declaration fields accepted by {@code artifact_begin} ({@code fileName}, {@code size}, {@code sha256} as 64
 * lowercase hex characters, {@code mediaType}). Rejects non-regular files, unreadable files, and files modified while
 * being read. Connects to nothing.
 */
public record PreparedFile(String fileName, long size, String sha256, String mediaType) {

    private static final Logger LOG = LoggerFactory.getLogger(PreparedFile.class);
    private static final String UNKNOWN_MEDIA_TYPE = "application/octet-stream";
    private static final int BUFFER_BYTES = TransferLimits.CHUNK_BYTES;

    /**
     * Size in bytes and 64-hex SHA-256 of a regular file that did not change while it was read, and the file it was: the bytes
     * that are sent later are read through {@link PlainFile#open} of {@code file}.
     */
    public record Measure(long size, String sha256, PlainFile file) {
    }

    /** Measures {@code file} and builds the declaration record with {@code name} or the file's own filename. */
    public static PreparedFile of(Path file, @Nullable String name) {
        Measure measure = measure(file);
        Path own = file.getFileName();
        String fileName = name != null ? name : own == null ? file.toString() : own.toString();
        return new PreparedFile(fileName, measure.size(), measure.sha256(), own == null ? UNKNOWN_MEDIA_TYPE : mediaType(own));
    }

    /**
     * Streams {@code file} once to compute its byte length and SHA-256, failing if it changes during the read. Every folder
     * above it must be a plain folder, and the file itself must be a regular file. It is opened through the first look at it
     * ({@link PlainFile#open}), so a file swapped between the check and the read never gives its bytes.
     */
    public static Measure measure(Path file) {
        PlainFile before = inspect(file);
        MessageDigest digest = newSha256();
        long count = 0L;
        try (InputStream in = Channels.newInputStream(before.open(file))) {
            byte[] buffer = new byte[BUFFER_BYTES];
            for (int read = in.readNBytes(buffer, 0, buffer.length); read > 0; read = in.readNBytes(buffer, 0, buffer.length)) {
                digest.update(buffer, 0, read);
                count += read;
            }
        } catch (IOException cause) {
            throw unreadable(file, cause);
        }
        if (count != before.size() || !Objects.equals(before, inspect(file))) {
            throw new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, String.valueOf(file),
                    "changed while being read");
        }
        return new Measure(count, HexFormat.of().formatHex(digest.digest()), before);
    }

    private static PlainFile inspect(Path file) {
        try {
            return PlainFile.inspect(file);
        } catch (IOException cause) {
            throw unreadable(file, cause);
        }
    }

    private static UsageException unreadable(Path file, IOException cause) {
        String reason = cause instanceof FileSystemException refused ? refused.getReason() : null;
        return new UsageException(ClientErrorCode.ATTACHMENTS_FILE_INVALID, cause, String.valueOf(file),
                reason == null ? cause.getClass().getSimpleName() : reason);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }

    /** The media type that the host has for the ending of the name; the file itself is not looked at again. */
    private static String mediaType(Path name) {
        try {
            String probed = Files.probeContentType(name);
            return probed == null ? UNKNOWN_MEDIA_TYPE : probed;
        } catch (IOException unknown) {
            LOG.debug("The media type of {} could not be detected.", name, unknown);
            return UNKNOWN_MEDIA_TYPE;
        }
    }
}
