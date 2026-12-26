// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Loaders for the tests of other packages of this module. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DriverLoaders {

    /**
     * A loader whose private copies go to {@code directory}, a folder that the calling test owns: the test can count
     * exactly the copies of this loader, which the temporary-file directory shared by other test JVMs does not show.
     */
    public static DriverLoader copyingInto(Path directory) {
        return new DriverLoader() {
            @Override
            Path copyDirectory() {
                return directory;
            }
        };
    }
}
