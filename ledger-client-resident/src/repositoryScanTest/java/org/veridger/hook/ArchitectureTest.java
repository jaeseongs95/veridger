// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import org.veridger.testing.ArchitectureRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-018 (code side): no reflection, web or data access in any hook class; the network only in the {@code resident} package;
 * ProcessBuilder/Process only in SystemHookAutostart; the process (System) only in Main.
 * The rules that every module keeps are checked for all of them in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final String RESIDENT_PACKAGE = "org.veridger.hook.resident..";
    private static final String AUTOSTART_BOUNDARY = "org.veridger.hook.install.SystemHookAutostart";

    private static final JavaClasses hook = ArchitectureRules.productionClasses("org.veridger.hook");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1964")
    @Test
    @DisplayName("HK-018 no hook class uses Runtime, reflection, foreign-memory, JDBC, data access or Lombok API; ProcessBuilder/Process live only in SystemHookAutostart; the web and network APIs live only in resident")
    void noForbiddenApi() {
        noClasses().that().resideOutsideOfPackage(RESIDENT_PACKAGE).should().dependOnClassesThat()
                .resideInAnyPackage("java.net..", "javax.net..", "jakarta.servlet..",
                        "org.springframework.web..", "org.springframework.http..").check(hook);
        // the resident package is the one place of a network API, and it is used there: the rule above is not vacuous for it
        assertThat(hook.stream().anyMatch(type -> "org.veridger.hook.resident".equals(type.getPackageName()))).isTrue();
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "java.sql..", "javax.sql..",
                        "java.lang.reflect..", "java.lang.foreign..", "lombok..",
                        // Spring Boot and the Spring Framework are the frame of the application; what the hook must not reach
                        // through them is a database and a transaction
                        "org.springframework.jdbc..", "org.springframework.data..", "org.springframework.transaction..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .check(hook);
        noClasses().that().doNotHaveFullyQualifiedName(AUTOSTART_BOUNDARY)
                .and().haveNameNotMatching("org\\.veridger\\.hook\\.install\\.SystemHookAutostart\\$.*")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Process")
                .check(hook);
        // SystemHookAutostart exists in the imported classes: the rule above is not vacuous for it
        assertThat(hook.stream().anyMatch(type -> AUTOSTART_BOUNDARY.equals(type.getName()))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1972")
    @Test
    @DisplayName("HK-037 (changed by SFR-020: a link is followed) the key file is opened once and read from that channel: no read of a path (readAllBytes, readString, readAllLines, newInputStream, newBufferedReader)")
    void keyFileIsNeverReadByPath() {
        noClasses().should().callMethod(java.nio.file.Files.class, "readAllBytes", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "readString", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "readAllLines", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "newInputStream", java.nio.file.Path.class,
                        java.nio.file.OpenOption[].class)
                .orShould().callMethod(java.nio.file.Files.class, "newBufferedReader", java.nio.file.Path.class)
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1970")
    @Test
    @DisplayName("HK-018 only Main touches java.lang.System (the exit code of the resident program; changed by the user decision of 2026-11-22: the standard streams belong to the light client now); the environment and the properties are read through the Spring Environment")
    void systemOnlyInMain() {
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hook.Main")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.System")
                .check(hook);
        noClasses().should().callMethod(System.class, "getenv")
                .orShould().callMethod(System.class, "getenv", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class, String.class)
                .orShould().callMethod(System.class, "getProperties")
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1973")
    @Test
    @DisplayName("HK-052 the resident hook logs with SLF4J only: no java.util.logging, no printStackTrace, and no System.out or System.err outside Main (which emits install-hook CLI output)")
    void loggingOnlyWithSlf4j() {
        noClasses().should().dependOnClassesThat().resideInAPackage("java.util.logging..")
                .orShould().callMethod(Throwable.class, "printStackTrace")
                .check(hook);
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hook.Main")
                .should().accessField(System.class, "out")
                .orShould().accessField(System.class, "err")
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6797")
    @Test
    @DisplayName("the hook declares no limit of its input or output of its own: the limits of the standard input, the request and the answer are those of Wire (ledger-hook-client)")
    void noLimitOfItsOwn() {
        noFields().should().haveNameMatching("MAX_(STDIN|REQUEST|ANSWER).*").check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7902")
    @Test
    @DisplayName("the server that gets the token is named by the file of connect only: no class of the MCP address reads the environment or a setting, which the folder of a project can set")
    void theServerIsNoSetting() {
        noClasses().that().resideInAPackage("org.veridger.hook.resident.mcp..").should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework.core.env..", "org.springframework.boot.context.properties..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.springframework.beans.factory.annotation.Value")
                .check(hook);
        assertThat(hook.contain("org.veridger.hook.resident.mcp.ServerConnections")).as("the rule is not vacuous").isTrue();
    }

    /** The dialects of the hosts, without the interface that the others use. */
    private static final DescribedPredicate<JavaClass> A_DIALECT = assignableTo(HostDialect.class)
            .and(not(equivalentTo(HostDialect.class))).as("a dialect of one host");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7882")
    @Test
    @DisplayName("only the dialect of a host knows its host: the signature, the keys, the command line and the resident program use no dialect class and name no client, so one host shows their rules for all")
    void onlyTheDialectsKnowTheirHost() {
        noClasses().that(not(A_DIALECT)).should().dependOnClassesThat(A_DIALECT).check(hook);
        noClasses().that(not(A_DIALECT)).and().doNotBelongToAnyOf(Client.class)
                .and().resideOutsideOfPackage("org.veridger.hook.install..")
                .should().accessField(Client.class, "CLAUDE").orShould().accessField(Client.class, "CODEX")
                .orShould().accessField(Client.class, "ANTIGRAVITY").check(hook);
    }
}
