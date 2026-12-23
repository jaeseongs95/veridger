// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.util.Arrays;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.veridger.database.driver.LedgerDataSourceConfiguration;

/**
 * Leaves the database of a deployment out of the component scan of a test: every scanned configuration that imports
 * {@link LedgerDataSourceConfiguration} (the DataSource of the registered driver, and with it the startup guard of the server
 * applications) is skipped, so that the test brings its own {@code DataSource} (a configuration of the test, such as the data
 * source on the copied database of the test platform). This is the decision of the test, made from the test sources;
 * the product has no switch for it. Used as {@code @TypeExcludeFilters(TestDatabaseScanFilter.class)}, with
 * {@link TestDriverRegistration} so that the product's conditions still hold by their own path.
 */
public final class TestDatabaseScanFilter extends TypeExcludeFilter {

    private static final String IMPORT = Import.class.getName();
    private static final String DATA_SOURCE_CONFIGURATION = LedgerDataSourceConfiguration.class.getName();

    @NullMarked
    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        Map<String, @Nullable Object> imported = reader.getAnnotationMetadata().getAnnotationAttributes(IMPORT, true);
        return imported != null && imported.get("value") instanceof String[] classes
                && Arrays.asList(classes).contains(DATA_SOURCE_CONFIGURATION);
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return other != null && other.getClass() == getClass();
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
