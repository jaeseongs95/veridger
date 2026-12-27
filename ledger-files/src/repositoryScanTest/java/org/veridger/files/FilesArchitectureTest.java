// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * The file protection module that the server, the CLI and the hook share: plain JDK code and its native boundary classes. The rules
 * that every module keeps are checked for all of them in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class FilesArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger.files");

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2339")
    @DisplayName("the module uses no network, process, reflection, JDBC, Spring, Jackson or other module of the product")
    void onlyTheJdkCore() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.net..", "javax.net..", "java.sql..", "javax.sql..",
                        "java.lang.reflect..", "org.springframework..", "tools.jackson..", "com.fasterxml..", "org.veridger.domain..",
                        "org.veridger.database..", "org.veridger.application..", "org.veridger.hook..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..",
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2336")
    @DisplayName("JNA is used by the boundary classes WindowsAccountNames, WindowsPinnedDirectory and WindowsProcessExit alone (no "
            + "java.lang.foreign), and those classes are reached only by WellKnownAccounts, PinnedDirectory and ProcessRelease "
            + "respectively")
    void theNativeBoundaryIsOneClass() {
        String accountBoundary = "org\\.veridger\\.files\\.WindowsAccountNames(\\$.*)?";
        String pinnedBoundary = "org\\.veridger\\.files\\.WindowsPinnedDirectory(\\$.*)?";
        String exitBoundary = "org\\.veridger\\.files\\.WindowsProcessExit(\\$.*)?";
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.lang.foreign..", "jdk.internal.foreign..").check(MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary).and().haveNameNotMatching(pinnedBoundary)
                .and().haveNameNotMatching(exitBoundary)
                .should().dependOnClassesThat().resideInAPackage("com.sun.jna..").check(MAIN);
        noClasses().that().haveNameNotMatching(accountBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.WellKnownAccounts")
                .should().dependOnClassesThat().haveNameMatching(accountBoundary).check(MAIN);
        noClasses().that().haveNameNotMatching(pinnedBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.PinnedDirectory")
                .should().dependOnClassesThat().haveNameMatching(pinnedBoundary).check(MAIN);
        noClasses().that().haveNameNotMatching(exitBoundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.files.ProcessRelease")
                .should().dependOnClassesThat().haveNameMatching(exitBoundary).check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.files.WindowsProcessExit").should().notBePublic().check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.files.WindowsAccountNames").should().notBePublic().check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.files.WindowsPinnedDirectory").should().notBePublic().check(MAIN);
    }
}
