// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Verifies CI credential and OIDC policy code and database schema contain zero CI vendor names or vendor-specific
 * claim names: every policy evaluates only standard OIDC claims and generic owner-defined claim rules.
 */
@VeridgerKind("UNIT")
class CiVendorNeutralityTest {

    private static final List<String> BANNED_WORDS = List.of(
            String.join("", "git", "hub"),
            String.join("", "git", "lab"),
            String.join("", "bit", "bucket"),
            String.join("", "circle", "ci"),
            String.join("", "jen", "kins"),
            String.join("", "build", "kite"),
            String.join("", "azure", "_devops"),
            String.join("", "workflow", "_ref"),
            String.join("", "job_workflow", "_ref"),
            String.join("", "repository", "_owner"),
            String.join("", "project", "_path"),
            String.join("", "namespace", "_path"),
            String.join("", "ref", "_protected"),
            String.join("", "environment", "_protected"),
            String.join("", "pipeline", "_source"));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1078")
    @Test
    @DisplayName("CI auth package and V50 schema migration contain no CI vendor names or vendor-specific claim names")
    void ciCodeAndSchemaAreStrictlyVendorNeutral() throws IOException {
        List<Path> targets = new ArrayList<>();
        Path ciDir = Path.of("src", "main", "java", "org", "veridger", "application", "ci");
        try (Stream<Path> walk = Files.walk(ciDir)) {
            walk.filter(Files::isRegularFile).forEach(targets::add);
        }
        Path v50 = Path.of("..", "ledger-database", "src", "main", "resources", "db", "V50__test_ci_auth.sql");
        if (Files.exists(v50)) {
            targets.add(v50);
        }
        assertThat(targets).isNotEmpty();

        List<String> violations = new ArrayList<>();
        for (Path file : targets) {
            String lower = Files.readString(file).toLowerCase(Locale.ROOT);
            for (String banned : BANNED_WORDS) {
                Pattern word = Pattern.compile("\\b" + Pattern.quote(banned) + "\\b");
                if (word.matcher(lower).find()) {
                    violations.add(file.getFileName() + " contains banned vendor token '" + banned + "'");
                }
            }
        }
        assertThat(violations).isEmpty();
    }
}
