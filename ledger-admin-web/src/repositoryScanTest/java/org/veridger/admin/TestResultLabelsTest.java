// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * A test result, a standing of a case and the state of a record are shown in the words of the reader, never as the token of the
 * wire, and a result has the badge of its own outcome: a skipped case is not drawn as a failure.
 */
@VeridgerKind("UNIT")
class TestResultLabelsTest {

    private static final Path TEMPLATES = Path.of("src", "main", "resources", "templates");
    /** A start tag; what a hidden tag holds is read by a script, not by the reader. */
    private static final Pattern TAG = Pattern.compile("<[a-z][^>]*>");
    private static final Pattern HIDDEN = Pattern.compile("\\shidden(?=[\\s>=])");
    /** A th:text that shows an outcome, a standing, a state or a status of a record as it comes, however deep the record is. */
    private static final Pattern RAW = Pattern.compile("th:u?text=\"[^\"]*?\\$\\{[^}\"]*?\\."
            + "(?:outcome|standing|state|status)\\(\\)(?:\\.(?:token|name)\\(\\))?}");
    /** A comparison of an outcome with one result, in either order. */
    private static final String COMPARED = "(?:\\.outcome\\(\\)\\s*(?:==|!=)\\s*'(?:PASS|FAIL)'"
            + "|'(?:PASS|FAIL)'\\s*(?:==|!=)\\s*[\\w.()]*?\\.outcome\\(\\))";
    /** A badge of an outcome that knows two outcomes only: one passes, every other one fails. */
    private static final Pattern TWO_BADGES = Pattern.compile("\\$\\{[^}\"]*?" + COMPARED
            + "}?\\s*\\?\\s*'badge badge-(?:PASS|FAIL)'\\s*:\\s*'badge badge-(?:PASS|FAIL)'");

    static List<String> placesIn(Path folder) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                Matcher tag = TAG.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (tag.find()) {
                    String text = tag.group();
                    if (!HIDDEN.matcher(text).find() && (RAW.matcher(text).find() || TWO_BADGES.matcher(text).find())) {
                        found.add(folder.relativize(file) + ": " + text);
                    }
                }
            }
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8401")
    @Test
    @DisplayName("no template shows the token of an outcome, a standing or a record state, or draws every outcome but a pass as a "
            + "failure")
    void resultsAreShownInWords() throws IOException {
        assertThat(placesIn(TEMPLATES)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8402")
    @Test
    @DisplayName("the rule finds a raw outcome, standing, state and status, also of a record inside another, and the badge of "
            + "two outcomes in either order, and not a label, the badge of the outcome, a hidden value that a script reads "
            + "or the badge of a yes or no")
    void theRuleFindsEveryForm(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("page.html"), """
                <span th:text="${r.outcome()}">PASS</span>
                <span th:text="${e.standing() == null} ? #{x} : ${e.standing().token()}">MET</span>
                <span class="badge" th:text="${e.state()}">CANCELLED</span>
                <span th:class="${r.outcome() == 'PASS'} ? 'badge badge-PASS' : 'badge badge-FAIL'">x</span>
                <span th:class="${@testPages.badgeClass(r.outcome())}" th:text="${@labels.testOutcome(r.outcome())}">PASS</span>
                <span th:text="${@labels.historyState(kind, e.state())}">CANCELLED</span>
                <span data-stored-state hidden th:text="${c.state()}">ACTIVE</span>
                <span th:class="${a.met()} ? 'badge badge-PASS' : 'badge badge-FAIL'" th:text="#{x}">x</span>
                <span th:text="${row.result().outcome()}">PASS</span>
                <span th:text="${e.standing()}">MET</span>
                <span th:text="${r.status()}">OPEN</span>
                <span th:class="${r.outcome() != 'PASS'} ? 'badge badge-FAIL' : 'badge badge-PASS'">x</span>
                <span th:class="${'PASS' == r.outcome()} ? 'badge badge-PASS' : 'badge badge-FAIL'">x</span>
                """);

        assertThat(placesIn(folder)).hasSize(9);
    }
}
