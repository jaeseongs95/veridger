// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.OwnerOnlyFiles;

/** The registration file and the one allowed directory of the JDBC drivers of {@link FullAdminTest}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DriverFolders {

    /** The real path: the registered path is a real path (symbolic links resolved), and the tests compare with it. */
    public static final Path DIRECTORY = temporaryDirectory();
    public static final Path REGISTRATION = DIRECTORY.resolve("jdbc-driver.yaml");
    /** The one allowed directory of the driver jars (ADM-060): the jars of the tests are copied into it. */
    public static final Path DRIVERS = driverDirectory();

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("admin-driver-page").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path driverDirectory() {
        try {
            return OwnerOnlyFiles.restrict(Files.createDirectory(DIRECTORY.resolve("drivers")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
