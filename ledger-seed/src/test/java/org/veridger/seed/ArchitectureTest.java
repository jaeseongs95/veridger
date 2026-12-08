// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** Architecture, principle, coding-scan, and file-system capability rules for {@code ledger-seed}. */
class ArchitectureTest {

    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("org.veridger.seed");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");
    private static final Path TEST_JAVA = Path.of("src", "test", "java");
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, MAIN_JAVA, PRINCIPLE_ALLOWED).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @DisplayName("R9-D0091 R9-D0092 the kind of the file system and the permissions of a file are asked and made in ledger-files only")
    void fileSystemCapabilityIsProbedInFilesOnly() {
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(MAIN);
    }

    @Test
    @DisplayName("ARC-001 .. ARC-007 / ARC-010 / ARC-018 / ARC-019: no forbidden APIs, env access, processes, mutable statics, or ambient time")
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
    @DisplayName("ARC-033 no operating system detection in main and test code")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(MAIN_JAVA, TEST_JAVA)).isEmpty();
    }

    @Test
    @DisplayName("ARC-036 / ARC-037 catch and string rules hold in main and test code")
    void codingScanRulesHold() {
        assertThat(CodingScan.catchProblems(Set.of(), "seed", MAIN_JAVA, TEST_JAVA)).isEmpty();
        assertThat(CodingScan.stringProblems(Set.of(), MAIN_JAVA, TEST_JAVA)).isEmpty();
    }

    @Test
    @DisplayName("ARC-1X-01 .. ARC-1X-03 / OPK-017 no 1.x references or retired request key names")
    void noOneXOrRetiredRequestKeyReferences() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
        NoOneXRules.noDependencyOnTheMigrationTool().check(MAIN);
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }

    @Test
    @DisplayName("Negative control: PrincipleRules detects variable.equals(variable) and ArchitectureRules detects System.getenv")
    void negativeControlDetectsVariableEqualsAndEnvironmentAccess(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("Sample.java"), "class Sample { boolean same(String a) { return a.equals(a.strip()); } }");
        assertThat(PrincipleRules.variableEquals(dir)).isNotEmpty();

        JavaClasses badEnv = new ClassFileImporter().importClasses(EnvAccessSample.class);
        assertThat(ArchitectureRules.noEnvironmentAccessAndValueAnnotation().evaluate(badEnv).hasViolation()).isTrue();
    }

    private static final class EnvAccessSample {
        String readTemp() {
            return System.getenv("TEMP");
        }
    }
}
