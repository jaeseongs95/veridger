// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.ProcessUser;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.files.ServiceRole;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.servertool.ServerErrorCode;

/**
 * Stores one secret per file in a directory that is created owner-only. The protection is given at creation and chosen by
 * the file system, never by the name of the operating system ({@link SecretProtection}): POSIX permissions 0700 (directory)
 * and 0600 (file), or on a file system with ACLs an ACL with an entry for the owner (everything) and one for the account of the
 * services (read; the services read what the installing user stores). A file system
 * with neither is refused for a creation (NON_POSIX_FILESYSTEM): nothing is stored with the default protection.
 *
 * <p>Reading and replacing what exists does not look at who may reach it. The personal edition trusts the whole PC: an
 * existing directory or file with wider access (an ACL entry for Users or Authenticated Users, which a folder on a data
 * volume inherits by default on Windows; group or other bits), another owner, or a link (it is followed) is used as it is.
 * Only a path of the wrong kind is refused: a file where the directory belongs, or a directory or another type where the
 * secret file belongs (UNEXPECTED_FILE_TYPE), and a stored secret whose file is empty (EMPTY_SECRET_FILE). There is no setting
 * that turns a check on.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class SecretStore {

    /** The most that is read of a stored secret: far more than a token, a password or a key, and no file that got the name by mistake. */
    static final int MAX_BYTES = 64 * 1024;

    private final Path directory;
    /**
     * The directory above {@link #directory} that has to exist, for it belongs to the installation (for example
     * {@code /etc/veridger}). The directories between the two are made as the secret directory is (the folder of a use,
     * {@link SecretVault}, below the secret directory). It is the parent of {@code directory} for a store of one directory only.
     */
    private final @Nullable Path floor;
    private final ProcessUser processUser;
    /** The services that read what is stored here ({@code SecretFolder.readers()}). */
    private final Set<ServiceRole> readers;

    /**
     * Refuses early (before the user types anything) when a secret cannot be stored: a file system that cannot hold an
     * owner-only file, a missing parent, a path of the wrong kind; creates nothing.
     */
    public void check(SecretName name) {
        protection();
        try {
            if (Files.exists(directory)) {
                requireKinds(name);
            } else {
                requireParent();
            }
        } catch (IOException e) {
            throw new FailureException(ErrorCode.IO_FAILED, e, directory.toString(), reason(e));
        }
    }

    /** Whether the secret is stored already. Refuses like {@link #check} when the store cannot be used for a secret. */
    public boolean exists(SecretName name) {
        check(name);
        return Files.exists(directory.resolve(name.value()));
    }

    /**
     * The stored value, to store it under a second name ({@code token-generate --copy-to}); the caller wipes it. It is read
     * from a regular file (a link is followed) whoever may reach it, never printed.
     *
     * @throws FailureException EMPTY_SECRET_FILE when the file is empty; UNEXPECTED_FILE_TYPE when the path is not a regular file
     */
    public char[] load(SecretName name) {
        try {
            requireKinds(name);
            Path file = directory.resolve(name.value());
            byte[] bytes;
            try (InputStream stream = Files.newInputStream(file)) {
                bytes = stream.readNBytes(MAX_BYTES + 1);
            }
            try {
                if (bytes.length > MAX_BYTES) {
                    throw new FailureException(ErrorCode.IO_FAILED, file.toString(), ErrorPhrase.LARGER_THAN_BYTES.text(MAX_BYTES));
                }
                if (bytes.length == 0) {
                    throw new FailureException(ServerErrorCode.EMPTY_SECRET_FILE, name.value());
                }
                CharBuffer chars = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes));
                char[] value = new char[chars.remaining()];
                chars.get(value);
                Arrays.fill(chars.array(), '\0');
                return value;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (CharacterCodingException e) {
            throw new FailureException(ErrorCode.INVALID_ENCODING, e);
        } catch (IOException e) {
            throw new FailureException(ErrorCode.IO_FAILED, e, directory.toString(), reason(e));
        }
    }

    /** Writes the value (UTF-8, no trailing newline) and returns the file. The caller wipes {@code value}. */
    public Path store(SecretName name, char[] value) {
        SecretProtection protection = protection();
        ByteBuffer bytes = encode(value);
        try {
            if (!Files.exists(directory)) {
                requireParent();
                createDirectories(protection);
            }
            requireKinds(name);
            Path target = directory.resolve(name.value());
            replace(name, bytes, protection);
            return target;
        } catch (IOException e) {
            throw new FailureException(ErrorCode.IO_FAILED, e, directory.toString(), reason(e));
        } finally {
            Arrays.fill(bytes.array(), (byte) 0);
        }
    }

    /**
     * The floor (for example /etc/veridger) belongs to the installation; only what is below it is created here. A path
     * between the floor and the directory that exists has to be a directory. A file where the secret directory belongs is
     * refused with UNEXPECTED_FILE_TYPE here, before anything is asked, not as a failure to make the folder after the input.
     */
    private void requireParent() throws IOException {
        if (floor == null) {
            return;
        }
        if (!Files.isDirectory(floor)) {
            throw new FailureException(ServerErrorCode.PARENT_MISSING, floor.toString());
        }
        Path next = floor;
        for (Path segment : floor.relativize(directory)) {
            next = next.resolve(segment);
            if (Files.exists(next)) {
                requireKind(next, true);
            }
        }
    }

    /** Makes the missing directories from the floor down to the directory, each with the protection (and settled before use). */
    private void createDirectories(SecretProtection protection) throws IOException {
        Path next = floor;
        for (Path segment : floor == null ? List.of(directory) : floor.relativize(directory)) {
            next = next == null ? segment : next.resolve(segment);
            if (!Files.exists(next)) {
                SecretProtection made = Objects.equals(next, directory) ? protection
                        : SecretProtection.above(next.getParent(), processUser, readers);
                Files.createDirectory(next, made.directoryAttributes());
                made.settle(next);
            }
        }
    }

    /**
     * The protection of this file system, readable by the services of this store; a file system with neither POSIX
     * permissions nor ACLs is refused.
     */
    private SecretProtection protection() {
        try {
            return SecretProtection.of(directory, processUser, readers);
        } catch (IOException e) {
            throw new FailureException(ErrorCode.IO_FAILED, e, directory.toString(), reason(e));
        }
    }

    /**
     * The directory (when it exists) has to be a directory, and the file of the secret (when it exists) a regular file; a link
     * is followed to what it points at. Nothing else is asked of an existing path: not its owner, not who may reach it.
     */
    private void requireKinds(SecretName name) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        requireKind(directory, true);
        Path target = directory.resolve(name.value());
        if (Files.exists(target)) {
            requireKind(target, false);
        }
    }

    private static void requireKind(Path path, boolean expectDirectory) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
        if (expectDirectory ? !attributes.isDirectory() : !attributes.isRegularFile()) {
            throw new FailureException(ErrorCode.UNEXPECTED_FILE_TYPE, path.toString());
        }
    }

    /**
     * Replaces the entry of that name by a new file that has its protection before the first byte of the secret is written. The
     * folder may be reached through a link, which is followed once, here; a link in place of the file is replaced itself.
     */
    private void replace(SecretName name, ByteBuffer bytes, SecretProtection protection) throws IOException {
        try (PinnedDirectory folder = PinnedDirectory.open(directory.toRealPath())) {
            // ceiling: the directory itself is not fsynced; a crash right after the move can still lose the rename.
            folder.writeAtomic(name.value(),
                    NewFile.of(NewFileMode.PRIVATE).protectedBy(protection).over(NewFile.Existing.ANY_FILE),
                    out -> out.write(bytes.array(), bytes.arrayOffset() + bytes.position(), bytes.remaining()));
        }
    }

    /** UTF-8 into one buffer that the caller wipes; unpaired surrogates are rejected, never replaced. */
    private static ByteBuffer encode(char[] value) {
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer bytes = ByteBuffer.allocate((int) (value.length * (double) encoder.maxBytesPerChar()));
        try {
            CoderResult result = encoder.encode(CharBuffer.wrap(value), bytes, true);
            if (result.isUnderflow()) {
                result = encoder.flush(bytes);
            }
            if (!result.isUnderflow()) {
                result.throwException();
            }
        } catch (CharacterCodingException e) {
            Arrays.fill(bytes.array(), (byte) 0);
            throw new FailureException(ErrorCode.INVALID_ENCODING, e);
        }
        bytes.flip();
        return bytes;
    }

    private static String reason(IOException e) {
        return e.getClass().getSimpleName();
    }
}
