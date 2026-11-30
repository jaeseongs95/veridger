// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/**
 * The schema version of the running product: the highest {@code V{n}__*.sql} file bundled in it. The startup guard
 * ({@code SchemaGuard}) lets the application start only when the database has every bundled file applied, so this is
 * the version of the database too, and it follows a new schema file without any setting that someone must raise. It
 * needs no database connection, so the page also works before a JDBC driver is registered. The files are read once.
 */
@Component
public final class BundledSchemaVersion implements SchemaVersionSource {

    private final int version;

    public BundledSchemaVersion(ResourcePatternResolver resolver, ObjectProvider<SchemaProperties> properties) {
        SchemaProperties schema = properties.getIfAvailable();
        this.version = MigrationFile.latestVersion(resolver,
                schema == null ? SchemaProperties.DEFAULT_LOCATION : schema.location());
    }

    @Override
    public int current() {
        return version;
    }
}
