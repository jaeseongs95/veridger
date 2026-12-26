// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;

/** The file that a command makes for {@code --out}: always a new one, never a replaced one. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class NewTarget {

    /**
     * The path of a file to make: its folder is there, no part of it is a link, and nothing has the name yet.
     *
     * @throws UsageException when the target cannot be written there ({@code TESTS_OUT_INVALID})
     */
    public static Path checked(CommandCall call, String raw) {
        Path target = call.path(raw, ErrorCode.TESTS_OUT_INVALID);
        Path parent = target.getParent();
        if (parent == null) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, raw);
        }
        refuseLinks(parent, raw, ErrorCode.TESTS_OUT_INVALID, true);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
        }
        return target;
    }

    /**
     * Refuses a folder that a link leads to.
     *
     * @throws UsageException {@code code}, with {@code raw} as the name of what was refused
     */
    public static void refuseLinks(Path directory, String raw, ErrorKey code, boolean requireExisting) {
        try {
            PathGuards.requirePlainDirectories(directory, requireExisting);
        } catch (IOException refused) {
            throw new UsageException(code, refused, raw);
        }
    }

    /**
     * Writes {@code content} to a new file that gets the name {@code target} when it is complete, so a failure leaves nothing
     * behind. Something that has the name already is never replaced.
     */
    public static void write(Path target, PinnedDirectory.Content content) {
        try {
            requireClear(target);
            try (PinnedDirectory folder = PinnedDirectory.open(target.getParent())) {
                folder.writeAtomic(target.getFileName().toString(),
                        NewFile.of(NewFileMode.PRIVATE).over(NewFile.Existing.NOTHING), out -> {
                            content.writeTo(out);
                            requireClear(target);
                        });
            }
        } catch (IOException failed) {
            throw new FailureException(ErrorCode.TESTS_OUT_FAILED, failed, target.toString(),
                    failed.getClass().getSimpleName());
        }
    }

    private static void requireClear(Path target) {
        Path parent = target.getParent();
        if (parent != null) {
            refuseLinks(parent, target.toString(), ErrorCode.TESTS_OUT_INVALID, false);
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.TESTS_OUT_INVALID, target.toString());
        }
    }
}
