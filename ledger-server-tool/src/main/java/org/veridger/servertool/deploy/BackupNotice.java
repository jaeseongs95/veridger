// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;

/**
 * What a command tells about the backup of a file that it did not render ({@link DeployFiles.Backup}): that it moved the
 * previous file there (the first run), or that the backup was there already with the same bytes and was left as it was (a
 * later run after a rollback).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class BackupNotice {

    static BiConsumer<Path, DeployFiles.Backup> told(CliOutput output, CliMessages messages) {
        return (backup, how) -> output.info(messages.get(switch (how) {
            case MOVED -> "render-deploy.kept";
            case KEPT -> "render-deploy.kept-existing";
        }, backup.toString()));
    }
}
