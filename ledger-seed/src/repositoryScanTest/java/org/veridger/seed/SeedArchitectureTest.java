// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.properties.HasName;
import com.tngtech.archunit.core.domain.properties.HasOwner;
import com.tngtech.archunit.lang.ArchRule;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * What {@code ledger-seed} promises beyond the rules that every module keeps, which are checked for all of them in
 * {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class SeedArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.seed");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7134")
    @Test
    @DisplayName("SET-101 the seed is read without a database and without a temporary file: no class uses JDBC, H2 or the file "
            + "protection of ledger-files, and none makes a temporary file or folder")
    void theSeedNeedsNoDatabaseAndNoTemporaryFile() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.h2..", "org.veridger.files..")
                .check(MAIN);
        temporaryFiles().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7135")
    @Test
    @DisplayName("negative control: the rule on temporary files finds a call of Files.createTempDirectory")
    void theTemporaryFileRuleFindsACall() {
        assertThat(temporaryFiles().evaluate(ArchitectureRules.classesOf(TemporaryFolderMaker.class)).hasViolation()).isTrue();
    }

    private static ArchRule temporaryFiles() {
        return noClasses().should().callMethodWhere(JavaCall.Predicates.target(HasName.Predicates.nameStartingWith("createTemp"))
                .and(JavaCall.Predicates.target(HasOwner.Predicates.With.owner(
                        JavaClass.Predicates.equivalentTo(Files.class).or(JavaClass.Predicates.equivalentTo(File.class))))));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2660")
    @DisplayName("ARC-004 / ARC-006 / ARC-019: no process, no standard stream, no transaction by hand and no ambient time")
    void coreArchitectureRulesHold() {
        ArchitectureRules.noProcessExecution().check(MAIN);
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
    }

    private static final class TemporaryFolderMaker implements Callable<Path> {
        @Override
        public Path call() throws IOException {
            return Files.createTempDirectory("sample");
        }
    }
}
