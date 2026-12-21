// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.ModuleSources;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;

/** The file protection module that the server, the CLI and the hook share: plain JDK code and one native boundary class. */
class FilesArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.files");
    private static final Path[] SOURCES = ModuleSources.allJavaRoots();
    private static final String ARCHITECTURE_TEST = "org.veridger.files.ArchitectureTest.";

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(MAIN, ModuleSources.MAIN_JAVA, Map.of()).stream();
    }

    @ParameterizedTest
    @MethodSource("principleRules")
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "thePrincipleRuleHolds(PrincipleRules$Rule)")
    @DisplayName("the principle rules hold in the main code")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "onlyTheJdkCore()")
    @DisplayName("the module uses no network, process, reflection, JDBC, Spring, Jackson or other module of the product")
    void onlyTheJdkCore() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.net..", "javax.net..", "java.sql..", "javax.sql..",
                        "java.lang.reflect..", "org.springframework..", "tools.jackson..", "com.fasterxml..", "org.veridger.domain..",
                        "org.veridger.database..", "org.veridger.application..", "org.veridger.hook..", "org.veridger.cli..",
                        "org.veridger.mcp..", "lombok..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .orShould().accessTargetWhere(SYSTEM_BEYOND_READS)
                .check(MAIN);
    }

    /** What of {@link System} the module may use: the monotonic clock (the limit of a lock wait) and a property (the temporary folder). */
    private static final Set<String> SYSTEM_READS = Set.of("nanoTime", "getProperty");

    /**
     * An access to {@link System} other than its two reads: the members that act on the process (exit, the environment, setting a
     * property, loading a library, the standard streams) stay out of the module.
     */
    private static final DescribedPredicate<JavaAccess<?>> SYSTEM_BEYOND_READS = DescribedPredicate.describe(
            "a member of java.lang.System other than " + SYSTEM_READS,
            access -> "java.lang.System".equals(access.getTargetOwner().getFullName()) && !SYSTEM_READS.contains(access.getName()));

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "theNativeBoundaryIsOneClass()")
    @DisplayName("JNA is used by the boundary classes WindowsAccountNames and WindowsPinnedDirectory alone (no java.lang.foreign), "
            + "and those classes are reached only by WellKnownAccounts and PinnedDirectory respectively")
    void theNativeBoundaryIsOneClass() {
        String accountBoundary = "org\\.veridger\\.files\\.WindowsAccountNames(\\$.*)?";
        String pinnedBoundary = "org\\.veridger\\.files\\.WindowsPinnedDirectory(\\$.*)?";
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.lang.foreign..", "jdk.internal.foreign..").check(MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary).and().haveNameNotMatching(pinnedBoundary)
                .should().dependOnClassesThat().resideInAPackage("com.sun.jna..").check(MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.WellKnownAccounts")
                .should().dependOnClassesThat().haveNameMatching(accountBoundary).check(MAIN);
        noClasses().that().haveNameNotMatching(pinnedBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.PinnedDirectory")
                .should().dependOnClassesThat().haveNameMatching(pinnedBoundary).check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.files.WindowsAccountNames").should().notBePublic().check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.files.WindowsPinnedDirectory").should().notBePublic().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "noMutableStatics()")
    @DisplayName("no mutable static state")
    void noMutableStatics() {
        fields().that().areStatic().should().beFinal().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "txf001_noHandMadeTransactions()")
    @DisplayName("TXF-001 no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint")
    void noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "noOperatingSystemDetection()")
    @DisplayName("ARC-033 no operating system detection in the main code and the code of every test suite")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(MAIN);
        assertThat(SourceRules.operatingSystemDetection(SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "catchRules()")
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch, in the main code and the code of every test suite")
    void catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "stringRules()")
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings, no string switch, no intern(), no new String(")
    void stringRules() {
        assertThat(CodingScan.stringProblems(Set.of(), SOURCES)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "arc1x01_noClassNamedAfterOneX()")
    @DisplayName("ARC-1X-01 no class or package of the module is named after 1.x")
    void noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(MAIN);
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "arc1x03_noOneXTextInMainSources()")
    @DisplayName("ARC-1X-03 no main source or resource of the module names 1.x")
    void noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = ARCHITECTURE_TEST + "opk017_noRetiredRequestKeyName()")
    @DisplayName("OPK-017 no main source or resource of the module uses a retired name of the request key")
    void noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
