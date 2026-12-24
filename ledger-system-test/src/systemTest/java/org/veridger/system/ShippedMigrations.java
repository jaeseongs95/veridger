// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** The schema files the product ships (V1 to Vn of {@code classpath:db/}), read as the migrator reads them. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ShippedMigrations {

    /** The number of schema files, so a new migration does not need a changed literal in the system tests. */
    static int count() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(ShippedMigrations.class.getClassLoader()),
                SchemaProperties.DEFAULT_LOCATION).size();
    }
}
