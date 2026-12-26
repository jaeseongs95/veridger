// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The schema files that a release carried, with the digests that the databases of its users have in their history. The list
 * grows with each release that adds a file; a line that is in it never changes.
 */
@VeridgerKind("UNIT")
class ReleasedMigrationsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7868")
    @Test
    @DisplayName("a released schema file is as it was released, its comments too: a database that has applied it would refuse to "
            + "start with another text")
    void aReleasedSchemaFileNeverChanges() throws IOException {
        List<String> released = new ClassPathResource("released-migrations.sha256")
                .getContentAsString(StandardCharsets.UTF_8).lines().toList();

        List<String> packaged = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)
                .stream().map(file -> file.digest().hex() + "  " + file.fileName()).toList();

        assertThat(released).isNotEmpty();
        assertThat(packaged).startsWith(released.toArray(String[]::new));
    }
}
