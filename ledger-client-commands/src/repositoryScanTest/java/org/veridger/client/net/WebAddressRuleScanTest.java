// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.net;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;

/** the rule for an address lives in one class, and the code that connects to or opens an address uses it. */
@VeridgerKind("UNIT")
class WebAddressRuleScanTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");

    /** A method of the name that decides loopback or literal, or a call that asks an address if it is loopback. */
    private static final Pattern OWN_RULE = Pattern.compile("\\bisLoopback\\w*\\s*\\(|\\bisLiteral\\s*\\(");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6219")
    @Test
    @DisplayName("no main source but WebAddress decides what a loopback host is, and the transfer, the OAuth sign-in and mcp-check depend on it")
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

        JavaClasses main = ArchitectureRules.productionClasses("org.veridger.client");
        for (String name : List.of("org.veridger.client.attachment.TransferEndpoint",
                "org.veridger.client.mcp.OAuthAccessTokenProvider", "org.veridger.client.mcp.McpCheckCommand")) {
            JavaClass user = main.get(name);
            assertThat(user.getDirectDependenciesFromSelf()).as(name)
                    .anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(WebAddress.class));
        }
    }
}
