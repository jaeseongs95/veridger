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

/**
 * The calls of the fragments that declare their values by hints instead of a parameter list. Thymeleaf checks nothing for
 * such a fragment, so this scan is what makes every call pass all the values the fragment declares.
 */
class TemplateFragmentContractTest {

    private static final Path TEMPLATES = Path.of("src", "main", "resources", "templates");

    @Test
    @DisplayName("every call of a fragment without a parameter list passes, as named arguments, exactly the values its opening hints declare")
    void callsPassTheDeclaredValues() throws IOException {
        TemplateFragmentCalls.Result result = TemplateFragmentCalls.check(templates());

        assertThat(result.checkedCalls()).as("calls of fragments without a parameter list").isGreaterThan(0);
        assertThat(result.violations()).as("calls that do not pass the declared values").isEmpty();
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
