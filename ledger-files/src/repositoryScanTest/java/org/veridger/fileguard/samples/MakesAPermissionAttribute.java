// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.fileguard.samples;

import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.function.Supplier;

/** Sample of the guard test: makes the creation attribute of a mode. */
public final class MakesAPermissionAttribute implements Supplier<FileAttribute<?>> {

    @Override
    public FileAttribute<?> get() {
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    }
}
