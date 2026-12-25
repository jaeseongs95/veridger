// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The rule scans themselves: a scan that finds nothing in a bad source lets every module pass. */
@VeridgerKind("UNIT")
class CodingScanTest {

    @TempDir
    private Path root;

    private List<String> problemsOf(String directory, String tryStatement) throws IOException {
        Path file = Files.createDirectories(root.resolve(directory)).resolve("Sample.java");
        Files.writeString(file, "class Sample {\n    void run() {\n        " + tryStatement + "\n    }\n}\n");
        return CodingScan.catchProblems(Set.of("Boundary.java"), "driver", root);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7869")
    @ParameterizedTest
    @ValueSource(strings = {
        "try { a(); } catch (Exception e) { log(e); }",
        "try { a(); } catch (final Throwable e) { log(e); }",
        "try { a(); } catch (java.lang.RuntimeException e) { log(e); }",
        "try { a(); } catch (IOException | Error e) { log(e); }",
        "try { a(); } catch (RuntimeException\n            | IOException e) { log(e); }",
        "try { a(); } catch (SQLException e) { throw new IllegalStateException(e); }",
        "try { a(); } catch (IOException e) { }",
        "try { a(); } catch (IOException e) { /* nothing */ }"})
    @DisplayName("the catch rule reports an empty block, and a broad type or SQLException that is caught and not passed on")
    void aCatchThatHidesAFailureIsReported(String tryStatement) throws IOException {
        assertThat(problemsOf("service", tryStatement)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7870")
    @ParameterizedTest
    @ValueSource(strings = {
        "try { a(); } catch (IOException e) { log(e); }",
        "try { a(); } catch (IOException | RuntimeException e) { if (x) { close(); } throw e; }",
        "try { a(); } catch (SQLException e) { failure.addSuppressed(e); }",
        "log(\"catch (Exception e) { }\"); // catch (Exception e) { }"})
    @DisplayName("the catch rule accepts a named type, a cleanup that throws the same failure again, and the text of a literal or comment")
    void aCatchThatHidesNothingIsAccepted(String tryStatement) throws IOException {
        assertThat(problemsOf("service", tryStatement)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7871")
    @Test
    @DisplayName("the catch rule accepts SQLException in the driver directory, and a broad type in a named boundary file, there alone")
    void theBoundariesAreAccepted() throws IOException {
        assertThat(problemsOf("driver", "try { a(); } catch (SQLException e) { log(e); }")).isEmpty();
        Files.writeString(root.resolve("Boundary.java"), "class Boundary { void run() { try { a(); } catch (Exception e) { log(e); } } }");
        assertThat(CodingScan.catchProblems(Set.of("Boundary.java"), "driver", root)).isEmpty();
        assertThat(CodingScan.catchProblems(Set.of(), "driver", root)).hasSize(1);
    }

    private List<String> stringProblemsOf(String condition) throws IOException {
        Files.writeString(root.resolve("Sample.java"), "class Sample {\n    boolean check() {\n        return " + condition + ";\n    }\n}\n");
        return CodingScan.stringProblems(root);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7892")
    @ParameterizedTest
    @ValueSource(strings = {
        "value.equals(\"literal\")",
        "myObjects.equals(\"literal\")",
        "name().equalsIgnoreCase(\"literal\")",
        "value == \"literal\"",
        "\"literal\" != value"})
    @DisplayName("the string rule reports equals called on a variable with a literal, and a literal compared with == or !=")
    void aStringComparisonThatFailsOnNullOrComparesObjectsIsReported(String condition) throws IOException {
        assertThat(stringProblemsOf(condition)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7893")
    @ParameterizedTest
    @ValueSource(strings = {
        "\"literal\".equals(value)",
        "Objects.equals(\"literal\", value) && java.util.Objects.equals(\"a\" + value, value)",
        "log(\"value.equals(1) == \") // value.equals(\"literal\")"})
    @DisplayName("the string rule accepts a literal that is asked, Objects.equals, and the text of a literal or comment")
    void aStringComparisonThatIsSafeIsAccepted(String condition) throws IOException {
        assertThat(stringProblemsOf(condition)).isEmpty();
    }
}
