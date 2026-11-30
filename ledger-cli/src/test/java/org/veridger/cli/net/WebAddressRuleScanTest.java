// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.net;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.CodingScan;

/** I-0135: the rule for an address lives in one class, and the code that connects to or opens an address uses it. */
class WebAddressRuleScanTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");

    /** A method of the name that decides loopback or literal, or a call that asks an address if it is loopback. */
    private static final Pattern OWN_RULE = Pattern.compile("\\bisLoopback\\w*\\s*\\(|\\bisLiteral\\s*\\(");

    @Test
    @DisplayName("I0135-18: no main source but WebAddress decides what a loopback host is, and the transfer, the OAuth sign-in and mcp-check depend on it")
    void oneClassHoldsTheAddressRule() throws IOException {
        List<String> others = new java.util.ArrayList<>();
        try (Stream<Path> walk = Files.walk(MAIN_SOURCES)) {
            for (Path file : walk.filter(path -> path.getFileName().toString().endsWith(".java")).sorted().toList()) {
                if ("WebAddress.java".equals(file.getFileName().toString())) {
                    continue;
                }
                if (OWN_RULE.matcher(CodingScan.strip(file)).find()) {
                    others.add(file.toString());
                }
            }
        }
        assertThat(others).as("main sources with a loopback or literal rule of their own").isEmpty();

        JavaClasses main = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.veridger.cli");
        for (String name : List.of("org.veridger.cli.attachment.TransferEndpoint",
                "org.veridger.cli.mcp.OAuthAccessTokenProvider", "org.veridger.cli.mcp.McpCheckCommand")) {
            JavaClass user = main.get(name);
            assertThat(user.getDirectDependenciesFromSelf()).as(name)
                    .anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(WebAddress.class));
        }
    }
}
