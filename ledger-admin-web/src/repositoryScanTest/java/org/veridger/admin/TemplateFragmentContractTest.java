// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The calls of the fragments: those of a fragment that declares its values by hints instead of a parameter list, for which
 * Thymeleaf checks nothing, pass all the values it declares, and the name of a fragment in a call means that fragment only.
 */
@VeridgerKind("UNIT")
class TemplateFragmentContractTest {

    private static final Path TEMPLATES = Path.of("src", "main", "resources", "templates");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7058")
    @Test
    @DisplayName("every call of a fragment without a parameter list passes, as named arguments, exactly the values its opening hints declare")
    void callsPassTheDeclaredValues() throws IOException {
        TemplateFragmentCalls.Result result = TemplateFragmentCalls.check(templates());

        assertThat(result.checkedCalls()).as("calls of fragments without a parameter list").isGreaterThan(0);
        assertThat(result.violations()).as("calls that do not pass the declared values").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7059")
    @Test
    @DisplayName("no element outside a called fragment has the name of the fragment as its tag: Thymeleaf would put it out with "
            + "every call")
    void fragmentNamesMeanOnlyTheFragment() throws IOException {
        assertThat(TemplateFragmentCalls.elementsTakenForFragments(templates())).isEmpty();
    }

    private static Map<String, String> templates() throws IOException {
        Map<String, String> templates = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(TEMPLATES)) {
            for (Path path : paths.filter(file -> file.toString().endsWith(".html")).sorted().toList()) {
                StringJoiner name = new StringJoiner("/");
                TEMPLATES.relativize(path).forEach(part -> name.add(part.toString()));
                templates.put(name.toString().substring(0, name.length() - ".html".length()),
                        Files.readString(path, StandardCharsets.UTF_8));
            }
        }
        return templates;
    }
}
