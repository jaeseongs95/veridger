// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;

/**
 * Writes the {@code ledger-cli} launcher wrapper ({@code ledger-cli} for POSIX shells or {@code ledger-cli.cmd} for
 * Windows {@code cmd.exe}) atomically inside a pinned directory. An existing file not written by Veridger is preserved
 * as {@code <name>.backup}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookWrapperWriter {

    /** Wrapper format selected by environment capability rather than operating-system name checks. */
    @RequiredArgsConstructor
    public enum WrapperKind {
        POSIX("ledger-cli"),
        WINDOWS_CMD("ledger-cli.cmd");

        @Getter
        private final String fileName;
    }

    private static final String POSIX_MARKER = "# Written by ledger-client-hook install-hook";
    private static final String PRIOR_POSIX_MARKER = "# Written by deploy/install-hook.sh";
    private static final String CMD_MARKER = "rem Written by ledger-client-hook install-hook";
    private static final String PRIOR_CMD_MARKER = "rem Written by deploy\\install-hook.cmd";
    private static final int MAX_WRAPPER_BYTES = 64 * 1024;

    /** Renders the wrapper script text using the requested format and safe escaping rules. */
    public static String render(WrapperKind kind, String installTag, String javaExecutable, String cliJarPath) {
        Objects.requireNonNull(kind, "kind");
        PinnedDirs.rejectControlBreaks(installTag, "installTag");
        Objects.requireNonNull(javaExecutable, "javaExecutable");
        Objects.requireNonNull(cliJarPath, "cliJarPath");
        return switch (kind) {
            case POSIX -> renderPosix(installTag, javaExecutable, cliJarPath);
            case WINDOWS_CMD -> renderWindowsCmd(installTag, javaExecutable, cliJarPath);
        };
    }

    /**
     * Writes the wrapper script atomically inside {@code cliBinDir}, preserving any unrecognized existing file as
     * {@code <name>.backup}. Returns the written path and whether a backup was created.
     */
    public static WriteResult write(
            WrapperKind kind,
            Charset charset,
            Path cliBinDir,
            String installTag,
            Path javaExecutable,
            Path cliJarPath) throws IOException {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(charset, "charset");
        Objects.requireNonNull(cliBinDir, "cliBinDir");
        String rendered = render(kind, installTag, javaExecutable.toString(), cliJarPath.toString());
        byte[] encoded = rendered.getBytes(charset);
        String fileName = kind.fileName();
        boolean backedUp = false;
        Path wrapperPath;
        try (PinnedDirectory dir = PinnedDirs.openOrCreate(cliBinDir)) {
            wrapperPath = dir.path().resolve(fileName);
            byte[] existing = readIfPresent(dir, fileName);
            if (existing != null && !isManagedWrapper(kind, existing, charset)) {
                dir.moveWithin(fileName, fileName + ".backup");
                backedUp = true;
            }
            // the shell wrapper is executable from the moment it has its name
            dir.writeAtomic(fileName, kind == WrapperKind.POSIX ? NewFileMode.WORLD_EXECUTABLE : NewFileMode.PRIVATE,
                    out -> out.write(encoded));
        }
        return new WriteResult(wrapperPath, backedUp);
    }

    /** Escapes one path for double-quoted use inside a {@code .cmd} batch file. */
    public static String escapeCmdQuoted(String value) {
        PinnedDirs.rejectControlBreaks(value, "batch path");
        if (value.indexOf('"') >= 0) {
            throw new IllegalArgumentException("batch wrapper path must not contain double quotes");
        }
        return "\"" + value.replace("%", "%%") + "\"";
    }

    /** Result of writing a launcher wrapper. */
    public record WriteResult(Path path, boolean backedUpExisting) {
    }

    private static String renderPosix(String installTag, String javaPath, String cliJarPath) {
        String javaWord = HostHookCommand.posixWord(javaPath);
        String jarWord = HostHookCommand.posixWord(cliJarPath);
        return "#!/bin/sh\n"
                + POSIX_MARKER + ": runs the ledger-cli.jar of the installation " + installTag
                + " with the Java of that installation. The next run of the installer replaces this file.\n"
                + "exec " + javaWord + " -jar " + jarWord + " \"$@\"\n";
    }

    private static String renderWindowsCmd(String installTag, String javaPath, String cliJarPath) {
        String javaWord = escapeCmdQuoted(javaPath);
        String jarWord = escapeCmdQuoted(cliJarPath);
        return "@echo off\r\n"
                + CMD_MARKER + ": runs the ledger-cli.jar of the installation " + installTag
                + " with the Java of that installation. The next run of the installer replaces this file.\r\n"
                + javaWord + " -jar " + jarWord + " %*\r\n"
                + "exit /b %ERRORLEVEL%\r\n";
    }

    private static byte @Nullable [] readIfPresent(PinnedDirectory dir, String fileName) throws IOException {
        try {
            return dir.readAllBytes(fileName, MAX_WRAPPER_BYTES);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private static boolean isManagedWrapper(WrapperKind kind, byte[] content, Charset charset) {
        String decoded;
        try {
            decoded = charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
        } catch (CharacterCodingException impossible) {
            return false;
        }
        String current = kind == WrapperKind.POSIX ? POSIX_MARKER : CMD_MARKER;
        String prior = kind == WrapperKind.POSIX ? PRIOR_POSIX_MARKER : PRIOR_CMD_MARKER;
        return decoded.contains(current) || decoded.contains(prior);
    }
}
