// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.ArchitectureRules;

/** R9-D0091 R9-D0092 (D-0045): the seed bundle makes its private temporary folder with {@code ledger-files}, never with the attributes of a file system. */
class ArchitectureTest {

    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("org.veridger.seed");

    @Test
    @DisplayName("R9-D0091 R9-D0092 the kind of the file system and the permissions of a file are asked and made in ledger-files only")
    void fileSystemCapabilityIsProbedInFilesOnly() {
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
    }
}
