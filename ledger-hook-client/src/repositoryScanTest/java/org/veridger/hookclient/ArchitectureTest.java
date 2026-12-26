// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;

/**
 * The light client that a host starts for every tool call uses {@code java.base}, the file protection of {@code ledger-files}
 * and, in its Windows process boundary only, JNA. It uses nothing else: no Spring, no Jackson, no logging library, no module of
 * the JDK beyond {@code java.base} (the loaded classes of a real call are checked by the process test of the hook module).
 * The rules that every module keeps are checked for all of them in {@code ledger-arch-checks}.
 */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses classes = ArchitectureRules.productionClasses("org.veridger.hookclient");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2371")
    @Test
    @DisplayName("the client depends only on java.base (no java.lang.foreign, java.net.http, java.logging, java.sql, java.xml, javax, jdk, sun; JNA only in WindowsIsolatedProcess) and on ledger-files (and the nullness annotations of JSpecify); no Spring, Jackson, SLF4J, Logback, Lombok or other product module")
    void onlyJavaBase() {
        String jnaBoundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "java.lang.foreign..", "java.net.http..", "java.util.logging..", "java.sql..", "java.xml..",
                        "java.desktop..", "java.management..", "java.naming..", "javax..", "jdk..", "sun..",
                        "org.springframework..", "tools.jackson..", "com.fasterxml..", "org.slf4j..", "ch.qos..",
                        "org.apache..", "lombok..", "org.veridger.domain..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.attestation..", "org.veridger.hook..",
                        "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool..", "org.veridger.mcp..")
                .check(classes);
        noClasses().that().haveNameNotMatching(jnaBoundary)
                .should().dependOnClassesThat().resideInAnyPackage("com.sun..").check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that().haveNameNotMatching(jnaBoundary)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java.lang..", "java.io..", "java.nio..", "java.net..", "java.util..", "java.time..",
                        "java.security..", "org.veridger.hookclient..", "org.veridger.files..", "org.jspecify.annotations..")
                .check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that().haveNameMatching(jnaBoundary)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java.lang..", "java.io..", "java.nio..", "java.net..", "java.util..", "java.time..",
                        "java.security..", "com.sun.jna..", "org.veridger.hookclient..", "org.veridger.files..", "org.jspecify.annotations..")
                .check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2367")
    @Test
    @DisplayName("the process (properties, environment, standard streams, exit) is read only by Main; no class logs or prints")
    void processOnlyInMain() {
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hookclient.Main")
                .should().callMethod(System.class, "getenv")
                .orShould().callMethod(System.class, "getenv", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class, String.class)
                .orShould().callMethod(System.class, "getProperties")
                .orShould().callMethod(System.class, "exit", int.class)
                .orShould().accessField(System.class, "in")
                .orShould().accessField(System.class, "out")
                .orShould().accessField(System.class, "err")
                .check(classes);
        noClasses().should().callMethod(Throwable.class, "printStackTrace").check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2363")
    @Test
    @DisplayName("the client uses no reflection, Runtime or java.lang.foreign; JNA is confined to package-private WindowsIsolatedProcess reached only by ResidentLauncher; ProcessBuilder stays in ResidentLauncher only")
    void processOnlyInTheLauncher() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.lang.reflect..", "java.lang.foreign..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime").check(classes);
        String boundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses().that().haveNameNotMatching(boundary)
                .should().dependOnClassesThat().resideInAnyPackage("com.sun.jna..").check(classes);
        noClasses().that().haveNameNotMatching(boundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveNameMatching(boundary).check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that()
                .haveFullyQualifiedName("org.veridger.hookclient.WindowsIsolatedProcess")
                .should().notBePublic().check(classes);
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder").check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7248")
    @Test
    @DisplayName("the limits of the standard input, the request and the answer of a hook call are declared in Wire and nowhere else")
    void limitsOnlyInWire() {
        fields().that().haveNameMatching("MAX_(STDIN|REQUEST|ANSWER).*").should().beDeclaredIn(Wire.class).check(classes);
    }
}
