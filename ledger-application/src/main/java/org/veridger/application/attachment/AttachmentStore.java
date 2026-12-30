// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.veridger.files.FileModes.makeReadOnly;
import static org.veridger.files.FileModes.makeWritable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.files.PathGuards;

/**
 * The files of the bodies: the one implementation of storing, appending, finishing, reading, checking, quarantining and removing
 * (common design 4.1 to 4.4). Everything here is file I/O. It is called by the entry points, never from inside a transaction
 * (principle 4.4): the use case first does its file work and then hands the result to one service method.
 *
 * <p>A file is {@code <directory>/<first two characters of the storage key>/<storage key>}: no extension, no original name. It is a
 * run of segments ({@link SegmentCipher}); a chunk is one segment; the finish appends the empty segment marked "last".
 *
 * <p>Appending (design 4.4): the one byte past the end of the file is locked with {@code tryLock(Long.MAX_VALUE - 1, 1, false)} and
 * never waited for; inside the lock the length
 * of the file is compared with the bytes the database knows of. Equal: the segment is appended and forced. Shorter: the file is
 * damaged. Longer: the tail is one of three things.
 * <ul>
 * <li>A whole segment that was appended and not recorded (a request that lost the race, or one whose transaction failed or still
 * runs). It is never cut off: it is opened with the number of this chunk and kept when it holds the same bytes, and the chunk is a
 * conflict when it holds others.</li>
 * <li>What a write left that was stopped halfway (the process or the machine ended, the disk was full): fewer bytes than the segment
 * that they begin, or nothing but zeros where the file had grown before its bytes were written ({@link #isTorn}). No request can
 * still need it, because a segment is written inside the lock. It is cut off, and the segment is written in its place.</li>
 * <li>Anything else is damage and a conflict; it stays as it is.</li>
 * </ul>
 *
 * <p>What the lock keeps apart, and what it does not: it keeps the appenders of one upload apart inside the one
 * process that appends, the MCP server ({@code AttachmentFlow}: the tools {@code artifact_chunk} and {@code artifact_finish}). Inside
 * one JVM the file lock table of the JDK refuses a second lock on the same file ({@link OverlappingFileLockException}) whatever the
 * operating system does; between two processes the lock is the lock of the operating system, and on a POSIX system such a lock is
 * released when the same process closes any other channel of that file (the JDK documentation of {@link FileLock}), for instance a
 * reader that finishes. So a second process must never append to an upload: the command line tool does not ({@code attachments-rekey}
 * writes a new file under a new storage key, and the other attachment commands read, move and delete files); a new process that
 * appends has to be given its own guard.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class AttachmentStore {

    /**
     * One page of a body: the bytes, where they start and the size of the whole body. The bytes are the opened content of an
     * attachment, so the text of a page names how many there are and never what they are.
     */
    public record Page(byte[] data, long offset, long totalSize) {

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Page(byte[] otherData, long otherOffset, long otherTotalSize)
                    && offset == otherOffset
                    && totalSize == otherTotalSize
                    && Arrays.equals(data, otherData));
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(data);
            result = 31 * result + Long.hashCode(offset);
            result = 31 * result + Long.hashCode(totalSize);
            return result;
        }

        @Override
        public String toString() {
            return "Page[data=" + data.length + " bytes, offset=" + offset + ", totalSize=" + totalSize + "]";
        }
    }

    /** What the whole file holds when every segment has been opened: the size and the SHA-256 of the plain bytes. */
    public record Content(long sizeBytes, Sha256 sha256) {
    }

    /** A file of the folder: its storage key and when it was last written. */
    public record StoredFile(StorageKey key, Instant lastModified) {
    }

    private static final String QUARANTINE = "orphans";
    private static final int MAX_SEGMENT = AttachmentProperties.CHUNK_BYTES + SegmentCipher.OVERHEAD;
    /**
     * The one byte that appenders lock: past the end of any file. A lock of the data would make the reads of the file wait on
     * Windows (its locks are mandatory); a lock past the end keeps the appenders of one upload apart and blocks no read.
     */
    private static final long LOCK_POSITION = Long.MAX_VALUE - 1;

    private final AttachmentProperties properties;
    private final PrivateFiles files;
    private final AttachmentKeys keys;
    private final SegmentCipher cipher;
    private final Path directory;
    private final boolean installationDefault;
    /** A folder of the product below the attachment directory ({@link #folder}): made on its first write, so it may not exist yet. */
    private final boolean productFolder;

    /** The store of the installation directory; {@link #at} and {@link #folder} give the stores of the other places. */
    public static AttachmentStore create(AttachmentProperties properties, PrivateFiles files, AttachmentKeys keys,
            SegmentCipher cipher) {
        return new AttachmentStore(properties, files, keys, cipher, properties.directory(), true, false);
    }

    /** Rows without a selected directory use the installation directory. */
    public AttachmentStore at(@Nullable String storageDirectory) {
        return storageDirectory == null ? this
                : new AttachmentStore(properties, files, keys, cipher, Path.of(storageDirectory), false, false);
    }

    /**
     * The product's own folder {@code <attachment directory>/<name>}, made owner-only when it is first written: the store of files
     * that are no attachments, such as uploaded test results. Its files lie one folder below it, so the check of the attachment
     * folders, which lists the files of each folder of the attachment directory, never takes them for files without a row.
     */
    public AttachmentStore folder(@Nullable String name) {
        if (name == null || !name.matches("[a-z][a-z-]{2,30}") || QUARANTINE.equals(name)) {
            throw new IllegalArgumentException("not a folder of the product: " + name);
        }
        return new AttachmentStore(properties, files, keys, cipher, directory.resolve(name), true, true);
    }

    private void prepareRoot() {
        if (installationDefault) {
            files.ensureDirectory(directory);
        } else if (managed()) {
            // a place that the owner's screen chose by its name: made here, owner-only, when an upload first needs it (the screen
            // runs in a process that may not write below the attachment directory)
            files.ensureDirectory(properties.locationsDirectory());
            files.ensureDirectory(directory);
            files.ensureDirectory(directory.resolve(QUARANTINE));
        } else {
            files.requireDirectory(directory);
        }
    }

    /** True for a place below {@code <installation directory>/locations}: the folder is the product's to make. */
    private boolean managed() {
        return !installationDefault && Objects.equals(directory.getParent(), properties.locationsDirectory());
    }

    /**
     * A place that was chosen and not made yet (no upload has begun in it), or a folder of the product that nothing has been written
     * to yet: it holds nothing and there is nothing to prepare.
     */
    private boolean pending() {
        try {
            return (managed() || productFolder) && !PrivateFiles.isPresent(directory);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    // ------------------------------------------------------------------------------------------------ start

    /** Makes the attachment directory and the quarantine folder, owner-only, when they are missing and requires both to be directories. */
    public void prepare() {
        if (pending()) {
            return;
        }
        prepareRoot();
        files.ensureDirectory(directory.resolve(QUARANTINE));
    }

    // ------------------------------------------------------------------------------------------------ disk space

    /**
     * Refuses the write when the usable space of the disk of the attachment directory, less the bytes to write, is below
     * {@code disk-margin-bytes}, whatever the two sizes are. This is not a limit of the product: the owner
     * has to free the disk (ARTIFACT_STORAGE_FULL, not retryable). A disk that cannot be read is no "full" disk but a failure of the
     * storage (ARTIFACT_STORAGE_IO_ERROR).
     *
     * <p>The directory is made first when it is missing (owner-only), the same rule as every write ({@code prepareFolder}):
     * a begin may come before the first write has made the folder, and the file store of a path that does not exist cannot be read. A
     * folder that cannot be made (its parent is missing, no right) or is a file is still the failure it is
     * (ARTIFACT_STORAGE_IO_ERROR, ARTIFACT_STORAGE_UNSAFE); nothing is measured on another folder instead. Who else may reach an
     * existing folder is not looked at.
     */
    public void requireDiskSpace(long requestedBytes) {
        prepareRoot();
        long usable;
        try {
            usable = Files.getFileStore(directory).getUsableSpace();
        } catch (IOException failure) {
            throw failed(failure);
        }
        long margin = properties.diskMarginBytes().toBytes();
        if (!hasRoom(usable, requestedBytes, margin)) {
            throw new ConflictException(ConflictCode.ARTIFACT_STORAGE_FULL,
                    List.of(Long.toString(requestedBytes), Long.toString(usable), Long.toString(margin)))
                    .withDetails(Map.of("requestedBytes", List.of(Long.toString(requestedBytes)),
                            "usableBytes", List.of(Long.toString(usable)), "marginBytes", List.of(Long.toString(margin))));
        }
    }

    /** Whether {@code margin}, which is never negative, stays free of {@code usable} after the write; no size makes it overflow. */
    static boolean hasRoom(long usable, long requestedBytes, long margin) {
        return usable >= margin && requestedBytes <= usable - margin;
    }

    // ------------------------------------------------------------------------------------------------ append

    /**
     * Appends the chunk as segment number {@code sequence} (design 4.4 steps 2 and 3), in the place of what a write that was stopped
     * halfway left.
     *
     * @param storedBytes the length of the file as the database records it
     * @return the length of the file after the chunk: what the database is to record
     * @throws ConflictException ARTIFACT_BUSY when the lock is held (nothing waits); ARTIFACT_CHUNK_CONFLICT when the tail holds
     *         another chunk or is damaged
     * @throws InfrastructureException ARTIFACT_CORRUPTED when the file is shorter than the database says
     */
    public long append(StorageKey key, String keyId, long storedBytes, long sequence, byte @Nullable [] plain,
            Sha256 chunkSha256) {
        if (plain == null || plain.length < 1 || plain.length > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("data", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        try {
            prepareFolder(key);
            // A file that is closed is closed by its data (the valid end segment right after the recorded bytes), never by its
            // permission bit: the finish made it read only, so opening it for writing would fail with an I/O error where the design
            // says "conflict" (4.4 step 3: no overwrite). The end segment is checked, so a file that is merely read only is not taken
            // for a closed one.
            if (PrivateFiles.isPresent(file, LinkOption.NOFOLLOW_LINKS) && endSegmentFollows(file, key, aes, storedBytes, sequence)) {
                throw conflict();
            }
            try (FileChannel channel = openForAppend(file, storedBytes, sequence);
                    FileLock lock = channel.tryLock(LOCK_POSITION, 1, false)) {
                if (lock == null) {
                    throw busy(null);
                }
                long size = channel.size();
                if (size > storedBytes && isTorn(channel, storedBytes, size, MAX_SEGMENT)) {
                    channel.truncate(storedBytes);
                    size = storedBytes;
                }
                if (size == storedBytes) {
                    requireDiskSpace(plain.length + (long) SegmentCipher.OVERHEAD);
                    byte[] segment = cipher.seal(aes, key, sequence, false, plain);
                    writeFully(channel, ByteBuffer.wrap(segment), size);
                    channel.force(true);
                    return size + segment.length;
                }
                if (size > storedBytes) {
                    requireSameTail(channel, storedBytes, size, aes, key, sequence, chunkSha256);
                    return size;
                }
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
        } catch (OverlappingFileLockException failure) {
            throw busy(failure);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    /**
     * Opens the file for an append. A request for the same chunk may have finished the file after the check of the end segment
     * above: it is read only then, and holds more than this request planned with, which is a conflict and no failure of the
     * storage. The open refuses before any lock can be taken, so the file is looked at after the refusal, not before the open.
     */
    private FileChannel openForAppend(Path file, long storedBytes, long sequence) throws IOException {
        try {
            return openForWriting(file, sequence == 0);
        } catch (AccessDeniedException refused) {
            if (PathGuards.attributesIfPresent(file, LinkOption.NOFOLLOW_LINKS)
                    .filter(attributes -> attributes.size() > storedBytes).isPresent()) {
                throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(), refused);
            }
            throw refused;
        }
    }

    /**
     * Opens a file that was not closed for its finish. Another finish may close it between the check of the end segment and this
     * open, which the read-only mark then refuses: the other request holds the upload, so this one is told to come again.
     */
    private FileChannel openForFinish(Path file, StorageKey key, AttachmentKeys.Key aes, long storedBytes, long sequence)
            throws IOException {
        try {
            return openForWriting(file, sequence == 0);
        } catch (AccessDeniedException refused) {
            if (endSegmentFollows(file, key, aes, storedBytes, sequence)) {
                throw busy(refused);
            }
            throw refused;
        }
    }

    /**
     * Opens the file for writing. Only an upload that has no chunk recorded yet ({@code mayCreate}: the first chunk, or the finish of
     * an upload of no chunk) makes its file; the file of an upload that has chunks exists, and when it does not the upload was removed
     * (the reaper) after the plan of this request: that is ARTIFACT_CORRUPTED, the answer for a missing file, and no new empty file
     * without a row is made.
     */
    private FileChannel openForWriting(Path file, boolean mayCreate) throws IOException {
        if (mayCreate) {
            return files.openReadWrite(file);
        }
        try {
            return files.openExistingReadWrite(file);
        } catch (NoSuchFileException missing) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of(), missing);
        }
    }

    /** True when exactly the end segment of number {@code sequence} follows {@code storedBytes}: the file is closed. Reads only. */
    private boolean endSegmentFollows(Path file, StorageKey key, AttachmentKeys.Key aes, long storedBytes, long sequence)
            throws IOException {
        try (FileChannel probe = files.openRead(file)) {
            return probe.size() - storedBytes == SegmentCipher.OVERHEAD && isEndMark(probe, storedBytes, aes, key, sequence);
        }
    }

    /**
     * True when the tail {@code [from, size)} is what a write of a segment of at most {@code longest} bytes left that was stopped
     * halfway: it ends inside the length of the segment, or its length is one that a segment can have and more than what follows it,
     * or it is nothing but zeros. A longer tail, and one with a length that no segment has, was not left by such a write.
     */
    private static boolean isTorn(FileChannel channel, long from, long size, int longest) throws IOException {
        long tailLength = size - from;
        if (tailLength > longest) {
            return false;
        }
        if (tailLength < SegmentCipher.LENGTH_BYTES) {
            return true;
        }
        ByteBuffer tail = ByteBuffer.allocate((int) tailLength);
        readFully(channel, tail, from);
        tail.flip();
        int following = tail.getInt(0);
        return following >= SegmentCipher.IV_BYTES + SegmentCipher.TAG_BYTES && following <= longest - SegmentCipher.LENGTH_BYTES
                ? following > tailLength - SegmentCipher.LENGTH_BYTES
                : Objects.equals(tail, ByteBuffer.allocate((int) tailLength));
    }

    private void requireSameTail(FileChannel channel, long from, long size, AttachmentKeys.Key aes, StorageKey key,
            long sequence, Sha256 chunkSha256) throws IOException {
        long tailLength = size - from;
        if (tailLength > MAX_SEGMENT) {
            throw conflict();
        }
        ByteBuffer tail = ByteBuffer.allocate((int) tailLength);
        readFully(channel, tail, from);
        tail.flip();
        int length = tail.getInt();
        if (length != tail.remaining()) {
            throw conflict();
        }
        byte[] body = new byte[length];
        tail.get(body);
        byte[] plain;
        try {
            plain = cipher.open(aes, key, sequence, false, body);
        } catch (InfrastructureException notThisChunk) {
            // a tail that does not open with the number of this chunk is the segment of another chunk (or damaged): a conflict
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(), notThisChunk);
        }
        if (!Objects.equals(Sha256.ofBytes(plain), chunkSha256)) {
            throw conflict();
        }
    }

    /**
     * The plain bytes of the recorded chunk number {@code sequence} of an unfinished upload, whose segment begins at
     * {@code position} of the {@code storedBytes} that the database records. Reads only.
     *
     * @throws InfrastructureException ARTIFACT_CORRUPTED when the file is missing or the segment does not hold
     */
    public byte[] recordedChunk(StorageKey key, String keyId, long position, long storedBytes, long sequence) {
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        requireStored(file);
        try (FileChannel channel = files.openRead(file)) {
            return cipher.open(aes, key, sequence, false, readBody(channel, position, storedBytes));
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    // ------------------------------------------------------------------------------------------------ finish

    /**
     * Closes the file (design 4.4, finish): inside the lock, with the file as long as the database says, every segment is opened and
     * the size and the SHA-256 of the plain bytes are checked against the declared ones; only then the end mark (the empty segment marked
     * "last") is appended, in the place of what an earlier finish left of it that was stopped halfway, and the file is made read only. A
     * finish that fails before that leaves the bytes as they were, so a retry or the chunks that are missing can still follow. A finish
     * that is repeated after it succeeded (its transaction failed) finds the valid end segment, checks again and changes nothing.
     * Whether the file is closed is read from its data and never from its permission bit; making the file read only after the finish is
     * a second guard.
     *
     * @return the length of the finished file
     * @throws ConflictException ARTIFACT_INCOMPLETE when a chunk was appended and is not recorded or bytes are missing;
     *         ARTIFACT_HASH_MISMATCH when the size or the SHA-256 is not the declared one; ARTIFACT_BUSY when the lock is held
     */
    public long finish(StorageKey key, String keyId, long storedBytes, long nextSequence, long declaredSize,
            Sha256 declaredSha256) {
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        try {
            prepareFolder(key);
            // Whether the file is closed is decided from its data (is its last segment the valid end segment?), never from its
            // permission bit: a process that runs as root can write a read-only file, and the bit is only a second guard.
            boolean exists = PrivateFiles.isPresent(file, LinkOption.NOFOLLOW_LINKS);
            boolean sealed = exists && endSegmentFollows(file, key, aes, storedBytes, nextSequence);
            if (exists && !sealed) {
                // the file is open for more bytes whatever its bit says: this class owns it and makes it writable
                makeWritable(file);
            }
            try (FileChannel channel = sealed ? files.openRead(file)
                    : openForFinish(file, key, aes, storedBytes, nextSequence);
                    FileLock lock = channel.tryLock(LOCK_POSITION, 1, sealed)) {
                if (lock == null) {
                    throw busy(null);
                }
                long size = channel.size();
                if (size < storedBytes) {
                    throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                }
                // the first look was taken without the lock: another finish may have closed the file since, so decide again inside it
                boolean marked = size - storedBytes == SegmentCipher.OVERHEAD
                        && isEndMark(channel, storedBytes, aes, key, nextSequence);
                if (sealed && !marked) {
                    // nothing of this class opens a closed file again
                    throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                }
                if (!marked && size > storedBytes && !isTorn(channel, storedBytes, size, SegmentCipher.OVERHEAD)) {
                    throw new ConflictException(ConflictCode.ARTIFACT_INCOMPLETE, List.of(ErrorPhrase.CHUNK_NOT_RECORDED.text()));
                }
                long[] plainBytesHolder = new long[1];
                String computedSha256 = Sha256Hex.stream(
                        sink -> plainBytesHolder[0] = walk(channel, storedBytes, nextSequence, aes, key, sink));
                long plainBytes = plainBytesHolder[0];
                if (plainBytes < declaredSize) {
                    throw new ConflictException(ConflictCode.ARTIFACT_INCOMPLETE,
                            List.of(ErrorPhrase.RECEIVED_BYTES.text(plainBytes, declaredSize)));
                }
                if (plainBytes != declaredSize) {
                    throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH,
                            List.of(ErrorPhrase.SIZE_DECLARED.text(plainBytes, declaredSize)));
                }
                if (!Objects.equals(computedSha256, declaredSha256.hex())) {
                    throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of("SHA-256"));
                }
                if (marked) {
                    makeReadOnly(file);
                    return size;
                }
                byte[] endMark = cipher.seal(aes, key, nextSequence, true, new byte[0]);
                channel.truncate(storedBytes);
                writeFully(channel, ByteBuffer.wrap(endMark), storedBytes);
                channel.force(true);
                makeReadOnly(file);
                return storedBytes + endMark.length;
            }
        } catch (OverlappingFileLockException failure) {
            throw busy(failure);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    private boolean isEndMark(FileChannel channel, long from, AttachmentKeys.Key aes, StorageKey key, long sequence)
            throws IOException {
        ByteBuffer tail = ByteBuffer.allocate(SegmentCipher.OVERHEAD);
        readFully(channel, tail, from);
        tail.flip();
        if (tail.getInt() != SegmentCipher.IV_BYTES + SegmentCipher.TAG_BYTES) {
            return false;
        }
        byte[] body = new byte[tail.remaining()];
        tail.get(body);
        try {
            return cipher.open(aes, key, sequence, true, body).length == 0;
        } catch (InfrastructureException notTheEndMark) {
            // a tail of the size of the end mark that does not open as the end mark is a chunk that was not recorded
            return false;
        }
    }

    /**
     * Opens the segments {@code 0 .. count - 1} that fill {@code [0, limit)}, feeds the plain bytes to the digest and returns their
     * number. The file must hold exactly those segments: another count, a length that does not fit or a tag that does not match is
     * damage.
     */
    private long walk(FileChannel channel, long limit, long count, AttachmentKeys.Key aes, StorageKey key,
            Sha256Hex.ChunkSink digest) throws IOException {
        byte[] prefix = SegmentCipher.aadPrefix(key);
        long position = 0;
        long plainBytes = 0;
        for (long index = 0; index < count; index++) {
            byte[] body = readBody(channel, position, limit);
            byte[] plain = cipher.openWithPrefix(aes, prefix, index, false, body);
            digest.update(plain, 0, plain.length);
            plainBytes += plain.length;
            position += SegmentCipher.LENGTH_BYTES + body.length;
        }
        if (position != limit) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
        }
        return plainBytes;
    }

    // ------------------------------------------------------------------------------------------------ read and check

    /**
     * Streams the entire decrypted plain body directly into {@code out} in a single linear pass over one open
     * {@link FileChannel} (O(S) instead of O(S^2) repeated paged reads). Every segment tag and the trailing empty
     * end mark are verified before returning; any tampering or truncation throws {@link InfrastructureException}.
     *
     * @return total plain bytes written to {@code out}
     * @throws IOException when writing to {@code out} fails
     * @throws InfrastructureException ARTIFACT_CORRUPTED when the file is missing, truncated, or fails GCM verification
     */
    public long stream(StorageKey key, String keyId, OutputStream out) throws IOException {
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        requireStored(file);
        byte[] prefix = SegmentCipher.aadPrefix(key);
        long plainBytes = 0;
        FileChannel channel;
        try {
            channel = files.openRead(file);
        } catch (IOException io) {
            throw failed(io);
        }
        try (FileChannel open = channel) {
            long size;
            try {
                size = open.size();
            } catch (IOException io) {
                throw failed(io);
            }
            if (size == 0) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
            long position = 0;
            long index = 0;
            while (position < size) {
                byte[] body;
                try {
                    body = readBody(open, position, size);
                } catch (IOException io) {
                    throw failed(io);
                }
                long next = position + SegmentCipher.LENGTH_BYTES + body.length;
                boolean last = next == size;
                byte[] plain = cipher.openWithPrefix(aes, prefix, index, last, body);
                if (last) {
                    if (plain.length != 0) {
                        throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                    }
                } else {
                    out.write(plain);
                    plainBytes += plain.length;
                }
                position = next;
                index++;
            }
            return plainBytes;
        }
    }

    /**
     * A page of the plain body: the segments that cover {@code [offset, offset + maxBytes)} are opened and their tags checked; the
     * lengths are followed to the end of the file, where the end mark has to be the last segment, so a cut-off tail, an end mark that
     * was removed and a swapped segment are found.
     *
     * @throws InfrastructureException ARTIFACT_CORRUPTED when the file is missing, its structure or a tag does not hold
     */
    public Page read(StorageKey key, String keyId, long offset, int maxBytes) {
        if (offset < 0) {
            throw ValidationException.invalid("offsetBytes", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        if (maxBytes < 1 || maxBytes > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("maxBytes", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        requireStored(file);
        byte[] prefix = SegmentCipher.aadPrefix(key);
        try (FileChannel channel = files.openRead(file)) {
            long size = channel.size();
            long position = 0;
            long plainStart = 0;
            long index = 0;
            long wantedEnd = offset > Long.MAX_VALUE - maxBytes ? Long.MAX_VALUE : offset + maxBytes;
            ByteBuffer collected = ByteBuffer.allocate(maxBytes);
            while (position < size) {
                // only the length is read to follow the structure; the body of a segment is read when it is opened
                int length = readLength(channel, position, size);
                long next = position + SegmentCipher.LENGTH_BYTES + length;
                boolean last = next == size;
                long plainLength = (long) length - SegmentCipher.IV_BYTES - SegmentCipher.TAG_BYTES;
                boolean overlaps = !last && plainStart + plainLength > offset && plainStart < wantedEnd;
                if (last || overlaps) {
                    byte[] body = readFully(channel, position + SegmentCipher.LENGTH_BYTES, length);
                    byte[] plain = cipher.openWithPrefix(aes, prefix, index, last, body);
                    if (last) {
                        if (plain.length != 0) {
                            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                        }
                    } else {
                        int from = (int) Math.max(0, offset - plainStart);
                        int to = (int) Math.min(plain.length, wantedEnd - plainStart);
                        collected.put(plain, from, to - from);
                    }
                }
                plainStart += plainLength;
                position = next;
                index++;
            }
            if (size == 0) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
            byte[] data = new byte[collected.position()];
            collected.flip();
            collected.get(data);
            return new Page(data, offset, plainStart);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    /**
     * Conservative upper bound of encrypted on-disk bytes for a bundle's declared payload bytes, including per-segment
     * framing ({@code LENGTH + IV + TAG}) and one encrypted end marker per file.
     */
    static long encryptedBytesUpperBound(long totalDeclaredBytes, int fileCount) {
        long clampedBytes = Math.max(0L, totalDeclaredBytes);
        long files = Math.max(1L, fileCount);
        long segmentOverhead = (long) SegmentCipher.LENGTH_BYTES + SegmentCipher.IV_BYTES + SegmentCipher.TAG_BYTES;
        long maxDataSegments = clampedBytes == 0L ? 0L : Math.max(files, Math.ceilDiv(clampedBytes, 4096L));
        long totalSegments = maxDataSegments + files;
        long overhead = totalSegments * segmentOverhead;
        return clampedBytes > Long.MAX_VALUE - overhead ? Long.MAX_VALUE : clampedBytes + overhead;
    }

    /** Opens every segment of the file and returns the size and SHA-256 of the plain bytes; any damage is ARTIFACT_CORRUPTED. */
    public Content verify(StorageKey key, String keyId) {
        AttachmentKeys.Key aes = keys.byId(keyId);
        Path file = pathOf(key);
        requireStored(file);
        byte[] prefix = SegmentCipher.aadPrefix(key);
        try (FileChannel channel = files.openRead(file)) {
            long size = channel.size();
            if (size == 0) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
            long[] plainBytesHolder = new long[1];
            String hex = Sha256Hex.stream(sink -> {
                long position = 0;
                long index = 0;
                long plainBytes = 0;
                while (position < size) {
                    byte[] body = readBody(channel, position, size);
                    long next = position + SegmentCipher.LENGTH_BYTES + body.length;
                    boolean last = next == size;
                    byte[] plain = cipher.openWithPrefix(aes, prefix, index, last, body);
                    if (last) {
                        if (plain.length != 0) {
                            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                        }
                    } else {
                        sink.update(plain, 0, plain.length);
                        plainBytes += plain.length;
                    }
                    position = next;
                    index++;
                }
                plainBytesHolder[0] = plainBytes;
            });
            return new Content(plainBytesHolder[0], Sha256.of(hex));
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    // ------------------------------------------------------------------------------------------------ rekey

    /**
     * Writes the body again under another key and another storage key (design 4.3, rekey): every segment of the old file is opened
     * (tag, number, end mark), sealed again for the new storage key with the new key, and written to a new file that is forced and
     * made read only. The old file is not touched. The row that makes the new file the current one is added by a service method
     * afterwards; a failure before that leaves the old row valid and the new file as a file without a row (the partial file is removed
     * when it can be).
     *
     * @throws InfrastructureException ARTIFACT_CORRUPTED when the old file does not pass; ARTIFACT_STORAGE_IO_ERROR when the new
     *         file cannot be written (it is never overwritten)
     */
    public void rekey(StorageKey from, String fromKeyId, StorageKey to, String toKeyId) {
        AttachmentKeys.Key oldKey = keys.byId(fromKeyId);
        AttachmentKeys.Key newKey = keys.byId(toKeyId);
        Path source = pathOf(from);
        Path target = pathOf(to);
        requireStored(source);
        try {
            prepareFolder(to);
            files.createFile(target);
        } catch (IOException failure) {
            throw failed(failure);
        }
        try (FileChannel in = files.openRead(source); FileChannel out = files.openReadWrite(target)) {
            long size = in.size();
            long position = 0;
            long written = 0;
            long index = 0;
            while (position < size) {
                byte[] body = readBody(in, position, size);
                long next = position + SegmentCipher.LENGTH_BYTES + body.length;
                boolean last = next == size;
                byte[] plain = cipher.open(oldKey, from, index, last, body);
                if (last && plain.length != 0) {
                    throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
                }
                byte[] sealed = cipher.seal(newKey, to, index, last, plain);
                writeFully(out, ByteBuffer.wrap(sealed), written);
                written += sealed.length;
                position = next;
                index++;
            }
            if (size == 0) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
            out.force(true);
            makeReadOnly(target);
        } catch (IOException | InfrastructureException failure) {
            try {
                remove(to);
            } catch (InfrastructureException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (failure instanceof IOException io) {
                throw failed(io);
            }
            throw (InfrastructureException) failure;
        }
    }

    // ------------------------------------------------------------------------------------------------ the folder

    /** True when the file of the key is in its place (not in the quarantine). */
    public boolean exists(StorageKey key) {
        try {
            return PathGuards.attributesIfPresent(pathOf(key), LinkOption.NOFOLLOW_LINKS)
                    .filter(BasicFileAttributes::isRegularFile).isPresent();
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    /** Requires the file of a row to be there: a missing one is ARTIFACT_CORRUPTED, one that cannot be looked at is not. */
    private static void requireStored(Path file) {
        try {
            if (!PrivateFiles.isPresent(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    /** Every file of the attachment folders (the quarantine is not listed) with its time of last write. */
    public List<StoredFile> list() {
        List<StoredFile> found = new ArrayList<>();
        if (pending()) {
            return found;
        }
        try (Stream<Path> folders = Files.list(directory)) {
            for (Path folder : folders.toList()) {
                if (!QUARANTINE.equals(folder.getFileName().toString()) && isOwnFolder(folder)) {
                    found.addAll(filesOf(folder));
                }
            }
        } catch (IOException failure) {
            throw failed(failure);
        }
        return found;
    }

    /** Every file of the quarantine with its time of last write. */
    public List<StoredFile> listQuarantined() {
        if (pending()) {
            return List.of();
        }
        try {
            // a missing storage folder is a failure, as for list(); only a quarantine not made yet is empty
            if (!PrivateFiles.isPresent(directory, LinkOption.NOFOLLOW_LINKS)) {
                throw new NoSuchFileException(directory.toString());
            }
            Path quarantine = directory.resolve(QUARANTINE);
            if (!PrivateFiles.isPresent(quarantine, LinkOption.NOFOLLOW_LINKS)) {
                return List.of();
            }
            PrivateFiles.requireOwnDirectory(quarantine);
            return filesOf(quarantine);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    /**
     * Whether {@code path} is a real folder of the storage: never a symbolic link and never a junction, which a check that
     * asks only whether it is a folder (also without following links) takes for one on Windows. One that is gone since it was listed
     * is none; one that cannot be read is a failure, because its files would be missing from the list without a word.
     */
    private static boolean isOwnFolder(Path path) throws IOException {
        return PathGuards.attributesIfPresent(path, LinkOption.NOFOLLOW_LINKS).filter(PrivateFiles::isOwnDirectory).isPresent();
    }

    private List<StoredFile> filesOf(Path folder) throws IOException {
        List<StoredFile> found = new ArrayList<>();
        try (Stream<Path> entries = Files.list(folder)) {
            for (Path entry : entries.toList()) {
                String name = entry.getFileName().toString();
                if (StorageKey.isFormat(name)) {
                    PathGuards.attributesIfPresent(entry, LinkOption.NOFOLLOW_LINKS).filter(BasicFileAttributes::isRegularFile)
                            .ifPresent(file -> found.add(
                                    new StoredFile(StorageKey.of(name), file.lastModifiedTime().toInstant())));
                }
            }
        }
        return found;
    }

    /** Moves a file that has no row to the quarantine; it is never deleted by the check. */
    public void quarantine(StorageKey key) {
        move(pathOf(key), quarantined(key));
    }

    /** Moves a quarantined file back to its place (its row exists again, for instance after a restore). */
    public void restore(StorageKey key) {
        prepareFolder(key);
        move(quarantined(key), pathOf(key));
    }

    /**
     * Deletes the quarantined files that {@code deletable} accepts (the explicit command only) and returns how many files were
     * deleted; the other files stay in the quarantine.
     */
    public int purgeQuarantine(Predicate<StorageKey> deletable) {
        int deleted = 0;
        for (StoredFile stored : listQuarantined()) {
            if (!deletable.test(stored.key())) {
                continue;
            }
            try {
                Path file = quarantined(stored.key());
                PrivateFiles.requireOwnFolder(file);
                makeWritable(file);
                if (Files.deleteIfExists(file)) {
                    deleted++;
                }
            } catch (IOException failure) {
                throw failed(failure);
            }
        }
        return deleted;
    }

    /** Deletes the file of an upload whose row is gone; true when there was one. */
    public boolean remove(StorageKey key) {
        Path file = pathOf(key);
        try {
            if (!PrivateFiles.isPresent(file.getParent(), LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            PrivateFiles.requireOwnFolder(file);
            if (!PrivateFiles.isPresent(file, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            makeWritable(file);
            return Files.deleteIfExists(file);
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    // ------------------------------------------------------------------------------------------------ details

    /**
     * Moves a file to a name that is free. A name that exists is never overwritten: the move fails instead (FileAlreadyExistsException).
     * {@code ATOMIC_MOVE} is not asked for, because it replaces an existing file on Windows and on Linux. Without it Windows refuses a
     * name that is taken in the rename itself. A POSIX system looks at the name and then renames, in two steps: a name is the random
     * key of one file, so a second file can come to it only by a repeat of the same move, which the caller (the check of the
     * attachments, one run at a time) does not make in parallel.
     */
    private void move(Path from, Path to) {
        try {
            if (PrivateFiles.isPresent(from, LinkOption.NOFOLLOW_LINKS)) {
                PrivateFiles.requireOwnFolder(from);
                PrivateFiles.requireOwnFolder(to);
                // a name that cannot be looked at is not taken for a free one: the move would replace what stands there
                if (PrivateFiles.isPresent(to, LinkOption.NOFOLLOW_LINKS)) {
                    throw new FileAlreadyExistsException(to.toString());
                }
                Files.move(from, to);
            }
        } catch (IOException failure) {
            throw failed(failure);
        }
    }

    private Path pathOf(StorageKey key) {
        return directory.resolve(key.folder()).resolve(key.hex());
    }

    private Path quarantined(StorageKey key) {
        return directory.resolve(QUARANTINE).resolve(key.hex());
    }

    private void prepareFolder(StorageKey key) {
        prepareRoot();
        files.ensureDirectory(directory.resolve(key.folder()));
    }

    /** The bytes after the length of the segment that starts at {@code position}; the segment has to end inside {@code limit}. */
    private static byte[] readBody(FileChannel channel, long position, long limit) throws IOException {
        int length = readLength(channel, position, limit);
        return readFully(channel, position + SegmentCipher.LENGTH_BYTES, length);
    }

    /** The length of the segment that starts at {@code position}, read from its 4 bytes only; the segment has to end inside {@code limit}. */
    private static int readLength(FileChannel channel, long position, long limit) throws IOException {
        if (limit - position < SegmentCipher.LENGTH_BYTES) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
        }
        ByteBuffer prefix = ByteBuffer.allocate(SegmentCipher.LENGTH_BYTES);
        readFully(channel, prefix, position);
        prefix.flip();
        int length = prefix.getInt();
        if (length < SegmentCipher.IV_BYTES + SegmentCipher.TAG_BYTES || length > MAX_SEGMENT - SegmentCipher.LENGTH_BYTES
                || position + SegmentCipher.LENGTH_BYTES + length > limit) {
            throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
        }
        return length;
    }

    private static byte[] readFully(FileChannel channel, long position, int length) throws IOException {
        ByteBuffer body = ByteBuffer.allocate(length);
        readFully(channel, body, position);
        return body.array();
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, at);
            if (read < 0) {
                throw new InfrastructureException(InfrastructureCode.ARTIFACT_CORRUPTED, List.of());
            }
            at += read;
        }
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            at += channel.write(buffer, at);
        }
    }

    private static ConflictException busy(@Nullable Throwable cause) {
        return new ConflictException(ConflictCode.ARTIFACT_BUSY, List.of(), cause);
    }

    private static ConflictException conflict() {
        return new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of());
    }

    private static InfrastructureException failed(IOException failure) {
        return new InfrastructureException(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR,
                List.of(failure.getClass().getSimpleName()), failure);
    }
}
