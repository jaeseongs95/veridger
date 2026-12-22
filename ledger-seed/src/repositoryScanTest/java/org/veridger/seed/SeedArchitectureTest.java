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
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.ModuleSources;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** The architecture, principle and source rules of {@code ledger-seed}, over its classes and the sources of every source set. */
class SeedArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.seed");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.thePrincipleRuleHolds(PrincipleRules$Rule)")
    @DisplayName("the principle rules (ARC-PRN-01 .. 06, TXP-001 .. 003, no embedded profile) hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.fileSystemCapabilityIsProbedInFilesOnly()")
    @DisplayName("the kind of the file system and the permissions of a file are asked and made in ledger-files only")
    void fileSystemCapabilityIsProbedInFilesOnly() {
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
    }

    @Test
    @DisplayName("SET-101 the seed is read without a database and without a temporary file: no class uses JDBC, H2 or the file "
            + "protection of ledger-files, and none makes a temporary file or folder")
    void theSeedNeedsNoDatabaseAndNoTemporaryFile() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.h2..", "org.veridger.files..")
                .check(MAIN);
        temporaryFiles().check(MAIN);
    }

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
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.coreArchitectureRulesHold()")
    @DisplayName("ARC-001 .. ARC-007 / ARC-010 / ARC-018 / ARC-019: no forbidden APIs, env access, processes, mutable statics, or "
            + "ambient time")
    void coreArchitectureRulesHold() {
        ArchitectureRules.noLombok().check(MAIN);
        ArchitectureRules.noSetAccessible().check(MAIN);
        ArchitectureRules.reflectionOnlyIn().check(MAIN);
        ArchitectureRules.noProcessExecution().check(MAIN);
        ArchitectureRules.noStandardStreamsAndOtherLoggers().check(MAIN);
        ArchitectureRules.noEnvironmentAccessAndValueAnnotation().check(MAIN);
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
        ArchitectureRules.noJsonTreeModels().check(MAIN);
        ArchitectureRules.noThreadLocalAndNoMutableStatics().check(MAIN);
        ArchitectureRules.staticFieldsAreFinal().check(MAIN);
        ArchitectureRules.noAmbientTime().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.noOperatingSystemDetection()")
    @DisplayName("ARC-033 no operating system detection in the main code and the code of every test suite")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.codingScanRulesHold()")
    @DisplayName("ARC-036 / ARC-037 the catch and string rules hold in the main code and the code of every test suite")
    void codingScanRulesHold() {
        assertThat(CodingScan.catchProblems(Set.of(), "seed", SOURCES)).isEmpty();
        assertThat(CodingScan.stringProblems(Set.of(), SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.noOneXOrRetiredRequestKeyReferences()")
    @DisplayName("ARC-1X-01, ARC-1X-03 / OPK-017 no 1.x references or retired request key names")
    void noOneXOrRetiredRequestKeyReferences() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.ArchitectureTest.negativeControlDetectsVariableEqualsAndEnvironmentAccess(Path)")
    @DisplayName("negative control: the rules find what they are for (variable.equals(variable), System.getenv) and the imported "
            + "classes are the main code only")
    void negativeControl(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("Sample.java"), "class Sample { boolean same(String a) { return a.equals(a.strip()); } }");

        assertThat(PrincipleRules.variableEquals(dir)).isNotEmpty();
        assertThat(ArchitectureRules.noEnvironmentAccessAndValueAnnotation()
                .evaluate(ArchitectureRules.classesOf(EnvironmentReader.class)).hasViolation()).isTrue();
        assertThat(MAIN.contain(SeedBundle.class)).isTrue();
        assertThat(MAIN.contain(SeedArchitectureTest.class)).isFalse();
    }

    private static final class TemporaryFolderMaker implements Callable<Path> {
        @Override
        public Path call() throws IOException {
            return Files.createTempDirectory("sample");
        }
    }

    private static final class EnvironmentReader implements Supplier<@Nullable String> {
        @Override
        public @Nullable String get() {
            return System.getenv("TEMP");
        }
    }
}
