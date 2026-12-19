// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import org.veridger.application.LedgerApplicationConfiguration;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Seeds the baseline issue categories of an initialized installation for service tests: one active and one retired, through
 * the common code service of the ledger services ({@link LedgerApplicationConfiguration}, which the application of the tests
 * imports as well).
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(LedgerApplicationConfiguration.class)
public class LedgerTestCategories {

    public record CategoriesSeeded() {
    }

    @Bean
    CategoriesSeeded categoriesSeeded(CommonCodeService codes, ObjectProvider<LedgerTestInfrastructure.SchemaMigrated> schema) {
        // a context that migrates its schema when it starts has the tables only once the migration ran; a copied one has them
        schema.getIfAvailable();
        codes.set(new CodeCommand("ISSUE_CATEGORY", "ARC", "구조", "Architecture", null, null, 1, "ACTIVE"),
                TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", "RETIRED", "폐기", "Retired", null, null, 9, "INACTIVE"),
                TestOwners.OWNER);
        return new CategoriesSeeded();
    }
}
