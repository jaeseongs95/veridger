// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The tests set and remove the variables of a child process through {@code ChildEnvironment} of the shared test fixtures, never
 * through the plain map of {@link ProcessBuilder#environment()}: Windows matches the names of variables without case, the map
 * keeps each name as it is written, and the shell that started the build decides the case of the inherited names. A plain
 * {@code put} adds a second variable next to an inherited one of another case, a plain {@code remove} leaves it in place.
 */
@VeridgerKind("UNIT")
class ChildEnvironmentRulesTest {

    /** A put, putAll or remove straight on the map of a process builder, called or handed on. */
    static final Pattern PLAIN_CHANGE = Pattern.compile("(?:.*\\.)?environment\\(\\)\\.(?:put|putAll|remove)");

    /**
     * The files that may change the map themselves, each with the number of such changes and the reason. The system tests have
     * no access to the fixtures and put only names whose whole family (LEDGER_, SPRING_) they removed without case just before.
     */
    private static final Map<String, Integer> ALLOWED = Map.of(
            "ledger-system-test/src/systemTest/java/org/veridger/system/JavaProcess.java", 1);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1709")
    @Test
    @DisplayName("HEI-04 no test source puts, adds or removes a variable of a child process through the plain map of ProcessBuilder.environment(); the file that must is named with its number of changes")
    void childVariablesGoThroughChildEnvironment() {
        assertThat(TestCodeRulesTest.countsOff(PLAIN_CHANGE, ALLOWED)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1708")
    @Test
    @DisplayName("HEI-04 the rule finds a put, a putAll and a remove on the map and as a method reference, however the call is laid out, and not the calls of ChildEnvironment, a text literal or a comment")
    void theRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        assertThat(TestCodeRulesTest.found(PLAIN_CHANGE, folder, """
                class Sample {
                    void plain() {
                        builder.environment().put("A", "1");
                        /* why */ builder.environment()
                                .putAll(env);
                        List.of("X").forEach(builder.environment()::remove);
                    }
                    /** {@code builder.environment().put} */
                    void shared() {
                        ChildEnvironment.put(builder.environment(), "A", "1");
                        ChildEnvironment.remove(builder.environment(), "X");
                        builder.environment().get("A");
                        String code = "builder.environment().put(\\"A\\", x)"; // builder.environment().remove("A")
                    }
                }
                """)).containsExactly("3: builder.environment().put", "4: builder.environment().putAll", "6: builder.environment().remove");
    }
}
