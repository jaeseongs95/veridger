// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IdentifierComparisonVariantsTest {

    @Test
    @DisplayName("the variants of a name differ from it in case or in an accent, each once")
    void theVariantsDifferInCaseOrAccent() {
        assertThat(IdentifierComparison.variants("V1__core_tables.sql"))
                .containsExactly("V1__CORE_TABLES.SQL", "v1__core_tables.sql", "V1__c\u00f3re_tables.sql");
        assertThat(IdentifierComparison.variants("x1")).containsExactly("X1");
        assertThat(IdentifierComparison.variants("123")).isEmpty();
    }
}
