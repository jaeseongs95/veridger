// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The rules over source text themselves: a rule that finds nothing in a bad source lets every module pass. */
@VeridgerKind("UNIT")
class SourceRulesTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2128")
    void negativeControl_theOperatingSystemRuleDetectsTheOsName(@TempDir Path dir) throws IOException {
        // the tokens are joined at run time so that this source file does not trip the rule it tests
        String key = String.join(".", "os", "name");
        Files.writeString(dir.resolve("BadOsName.java"), "class BadOsName { String s = System.getProperty(\"" + key + "\"); }");
        String helper = "is" + "Windows";
        Files.writeString(dir.resolve("BadHelper.java"), "class BadHelper { boolean x = " + helper + "(); }");
        String sep = "path" + "Separator";
        Files.writeString(dir.resolve("BadPathSep.java"),
                "class BadPathSep { boolean x = \";\".equals(java.io.File." + sep + "); }");
        Files.writeString(dir.resolve("GoodPathSep.java"),
                "class GoodPathSep { String x = String.join(java.io.File." + sep + ", \"a\", \"b\"); }");

        List<String> detected = SourceRules.operatingSystemDetection(dir);
        assertThat(detected).hasSize(3);
        assertThat(detected).anyMatch(p -> p.contains("BadOsName.java"))
                .anyMatch(p -> p.contains("BadHelper.java"))
                .anyMatch(p -> p.contains("BadPathSep.java"))
                .noneMatch(p -> p.contains("GoodPathSep.java"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8702")
    @Test
    @DisplayName("a build script that decides by the path separator or asks Gradle for the operating system is found, also when "
            + "the script is named by itself; one that splits the PATH by the separator is not")
    void theOperatingSystemRuleReadsBuildScripts(@TempDir Path dir) throws IOException {
        // joined at run time so that this source file does not trip the rule it tests
        String sep = "File.path" + "Separator";
        Path sniffing = Files.writeString(dir.resolve("build.gradle.kts"),
                "val npm = if (" + sep + " == \";\") \"npm.cmd\" else \"npm\"\n");
        Path asking = Files.writeString(dir.resolve("asking.gradle.kts"),
                "val os = " + "Operating" + "System.current()\n");
        Files.writeString(dir.resolve("probing.gradle.kts"), "val folders = System.getenv(\"PATH\").split(" + sep + ")\n");

        assertThat(SourceRules.operatingSystemDetection(dir)).hasSize(2)
                .anyMatch(p -> p.startsWith(sniffing + ": ")).anyMatch(p -> p.startsWith(asking + ": "));
        assertThat(SourceRules.operatingSystemDetection(sniffing)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7990")
    @Test
    @DisplayName("an annotation that injects a part is found behind another annotation, a comment or a literal, and by its full name; the words in a text or a comment are not")
    void theInjectionRuleReadsTheCodeAlone(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("Injected.java"), """
                class Injected {
                    @Qualifier("primary") @Autowired Foo first;
                    /* ctor */ @Autowired(required = false) Foo second;
                    @Value("x") @jakarta.inject.Inject Foo third;
                    void set(@Lazy @ Autowired Foo fourth) { }
                }
                """);
        Files.writeString(dir.resolve("Clean.java"), """
                /** Not {@code @Autowired}: @Inject */
                class Clean {
                    // @Autowired
                    @AutowiredLike String text = "@Autowired";
                }
                """);

        assertThat(SourceRules.injectionAnnotations(dir)).extracting(place -> place.substring(place.indexOf(".java:")))
                .containsExactly(".java:2: @Autowired", ".java:3: @Autowired", ".java:4: @jakarta.inject.Inject", ".java:5: @Autowired");
    }
}
