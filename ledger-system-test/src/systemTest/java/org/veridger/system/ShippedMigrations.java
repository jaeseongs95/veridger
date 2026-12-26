// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.io.IOException;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The schema files the product ships (V1 to Vn), as the packaged jar that applies them holds them. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ShippedMigrations {

    private static final Pattern LIBRARY = Pattern.compile("BOOT-INF/lib/ledger-database-[^/]+\\.jar");
    private static final Pattern SCHEMA_FILE = Pattern.compile("db/V\\d+__\\w+\\.sql");

    /** The number of schema files, so a new migration does not need a changed literal in the system tests. */
    static int count(Path tool) throws IOException {
        try (ZipFile jar = new ZipFile(tool.toFile())) {
            ZipEntry library = jar.stream().filter(entry -> LIBRARY.matcher(entry.getName()).matches()).findFirst()
                    .orElseThrow(() -> new AssertionError("no library with the schema files in " + tool));
            int files = 0;
            try (ZipInputStream content = new ZipInputStream(jar.getInputStream(library))) {
                for (ZipEntry entry = content.getNextEntry(); entry != null; entry = content.getNextEntry()) {
                    if (SCHEMA_FILE.matcher(entry.getName()).matches()) {
                        files++;
                    }
                }
            }
            return files;
        }
    }
}
