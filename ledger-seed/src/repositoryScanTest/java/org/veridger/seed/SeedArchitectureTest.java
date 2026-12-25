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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.ModuleSources;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** The architecture, principle and source rules of {@code ledger-seed}, over its classes and the sources of every source set. */
@VeridgerKind("UNIT")
class SeedArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.seed");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2663")
    @DisplayName("the principle rules hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2665")
    @DisplayName("the kind of the file system and the permissions of a file are asked and made in ledger-files only")
    void fileSystemCapabilityIsProbedInFilesOnly() {
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
    }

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
    @DisplayName("ARC-001 / ARC-004 / ARC-006 / ARC-018 / ARC-019: no Lombok at run time, no process, no standard stream, no "
            + "transaction by hand, no mutable static and no ambient time")
    void coreArchitectureRulesHold() {
        ArchitectureRules.noLombok().check(MAIN);
        ArchitectureRules.noProcessExecution().check(MAIN);
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2664")
    @DisplayName("ARC-033 no operating system detection in the main code and the code of every test suite")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2662")
    @DisplayName("ARC-036 / ARC-037 the catch and string rules hold in the main code and the code of every test suite")
    void codingScanRulesHold() {
        assertThat(CodingScan.catchProblems(Set.of(), "seed", SOURCES)).isEmpty();
        assertThat(CodingScan.stringProblems(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2666")
    @DisplayName("negative control: the rule on equals finds variable.equals(variable), and the imported classes are the main code "
            + "only")
    void negativeControl(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("Sample.java"), "class Sample { boolean same(String a) { return a.equals(a.strip()); } }");

        assertThat(PrincipleRules.variableEquals(dir)).isNotEmpty();
        assertThat(MAIN.contain(SeedBundle.class)).isTrue();
        assertThat(MAIN.contain(SeedArchitectureTest.class)).isFalse();
    }

    private static final class TemporaryFolderMaker implements Callable<Path> {
        @Override
        public Path call() throws IOException {
            return Files.createTempDirectory("sample");
        }
    }
}
