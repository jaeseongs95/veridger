// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        "try { a(); } catch (IOException e) { /* nothing */ }",
        "try { a(); } catch (final\tException e) { log(e); }",
        "try { a(); } catch (@Marked(\"\") Exception e) { log(e); }",
        "try { a(); } catch (Exception e) { if (b) { throw e; } }",
        "try { a(); } catch (Exception e) { if (b) throw e; return; }",
        "try { a(); } catch (Exception e) { while (b) { return; } throw e; }",
        "try { a(); } catch (Exception e) { try { throw e; } catch (IOException again) { log(again); } }",
        "try { a(); } catch (Exception e) { throw new IllegalStateException(e); }",
        "try { a(); } catch (Exception e) { other.addSuppressed(e); }",
        "try { b(); throw other; } catch (Exception e) { other.addSuppressed(e); }",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); return; } throw failure;",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } if (false) { throw failure; }",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } if (b) { return; } throw failure;",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } if (b) { return; } else { throw failure; }",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } Runnable later = () -> { throw failure; };",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } failure = null; if (failure != null) { throw failure; }",
        "try { a(); } catch (Exception e) { failure.addSuppressed(e); } failure = new IllegalStateException(); throw failure;",
        "try { a(); } catch (Exception e) { if (first == null) { first = e; return; } first.addSuppressed(e); } throw first;",
        "try { a(); } catch (Exception e) { first = e; } if (first == null) { throw first; }",
        "try { a(); } catch (Exception e) { Error failure = new Error(); failure.addSuppressed(e); } throw failure;",
        "try { a(); } catch (Exception e) { e = new IllegalStateException(); throw e; }",
        "try { a(); } catch (Exception e) { first = e; } try { throw first; } catch (IOException again) { log(again); }",
        "try { a(); } catch (Exception e) { other.addSuppressed(); throw other; }",
        "try { a(); } catch (Exception e) { try { throw e; } finally { return; } }",
        "try { a(); } catch (Exception e) { do { if (b) { break; } throw e; } while (true); }",
        "try { a(); } catch (Exception e) { switch (kind) { case 1: throw e; case 2: break; default: throw e; } }",
        "try { a(); } catch (Exception e) { for (e = other; b; ) { log(); } throw e; }",
        "try { a(); } catch (Exception e) { for (int i = 0; b; e = other) { log(); } throw e; }",
        "try { a(); } catch (Exception e) { while (true) { log(e); } }",
        "try { a(); } catch (Exception e) { for (;;) { log(e); } }",
        "try { a(); } catch (Exception e) { do { log(e); } while (true); }",
        "try { a(); } catch (Exception e) { throw failureOf(e = other, e); }",
        "try { a(); } catch (Exception e) { synchronized (e = other) { throw e; } }",
        "try { a(); } catch (Exception e) { switch (e = other) { default: throw e; } }",
        "try { a(); } catch (Exception e) { try (Closeable open = open(e = other)) { throw e; } }"})
    @DisplayName("the catch rule reports an empty block, and a broad type or SQLException that is not passed on on every way through the block, however the catch is written")
    void aCatchThatHidesAFailureIsReported(String tryStatement) throws IOException {
        assertThat(problemsOf("service", tryStatement)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7870")
    @ParameterizedTest
    @ValueSource(strings = {
        "try { a(); } catch (IOException e) { log(e); }",
        "try { a(); } catch (IOException | RuntimeException e) { if (x) { close(); } throw e; }",
        "try { a(); } catch (SQLException e) { failure.addSuppressed(e); } throw failure;",
        "try { a(); } catch (Exception e) { if (b) { throw e; } else { failure.addSuppressed(e); } } throw failure;",
        "try { a(); } catch (Error e) { if (first == null) { first = e; } else { first.addSuppressed(e); } } if (first != null) { throw first; }",
        "try { a(); } catch (Exception e) { for (Part part : parts) { if (part == null) { continue; } close(part); } throw e; }",
        "try { a(); } catch (Exception e) { switch (kind) { case 1: log(e); default: throw e; } }",
        "try { a(); } catch (Exception e) { while (true) { if (retry(e)) { throw e; } } }",
        "try { a(); } catch (Exception e) { for (;;) { if (retry(e)) { break; } } throw e; }",
        "try { a(); } catch (Exception e) { for (int i = 0; i < 3; i++) { log(e); } throw e; }",
        "try { a(); } catch (Exception e) { synchronized (lock) { throw e; } }",
        "try { a(); } catch (Exception e) { try (Closeable open = open()) { throw e; } }",
        "try { a(); } catch (Exception e) { try { b(); } catch (IOException again) { e.addSuppressed(again); } finally { log(); } throw e; }",
        "try { a(); } catch (Exception e) { first = (RuntimeException) e; } finally { close(); } if (first != null) { throw first; }",
        "try { while (b) { try { a(); } catch (Exception e) { failure.addSuppressed(e); } } } finally { log(); } throw failure;",
        "try { try { a(); } catch (Exception e) { log(e); throw e; } } catch (IOException e) { log(e); }",
        "log(\"catch (Exception e) { }\"); // catch (Exception e) { }"})
    @DisplayName("the catch rule accepts a named type, a cleanup that throws the same failure again or keeps it in the one that is thrown, and the text of a literal or comment")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7987")
    @Test
    @DisplayName("an empty block of a broad type is reported for both, also when the code behind it throws a failure of the same name")
    void anEmptyBlockEndsAtItsOwnBrace() throws IOException {
        assertThat(problemsOf("service", "try { a(); } catch (Exception e) {} throw e;"))
                .satisfiesExactly(empty -> assertThat(empty).contains("empty catch block"),
                        broad -> assertThat(broad).contains("catches Exception"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7988")
    @Test
    @DisplayName("in the code of tests SQLException may be the cause of the failure that is thrown on every way, and nothing less")
    void testsMaySayWhatAStatementWasFor() throws IOException {
        Path file = root.resolve("Sample.java");
        Files.writeString(file, """
                class Sample {
                    void told() { try { a(); } catch (SQLException e) { throw new IllegalStateException("cannot read", e); } }
                    void asked() { try { a(); } catch (SQLException e) { if (b) { throw failureOf(e); } throw e; } }
                }
                """);
        assertThat(CodingScan.catchProblemsOfTests(Set.of(), root)).isEmpty();
        Files.writeString(file, """
                class Sample {
                    boolean hidden() { try { a(); } catch (SQLException e) { if (b) { return false; } throw new IllegalStateException(e); } }
                    void changed() { try { a(); } catch (SQLException e) { throw new CustomFailure(e = other, e); } }
                    void causeless() { try { a(); } catch (SQLException e) { throw new IllegalStateException("cannot read"); } }
                    void withoutCause() { try { a(); } catch (SQLException e) { throw new CustomFailure(e, null); } }
                }
                """);
        assertThat(CodingScan.catchProblemsOfTests(Set.of(), root)).hasSize(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7989")
    @Test
    @DisplayName("a source that the parser refuses is an error of the scan and not a file without problems")
    void aSourceThatIsNoJavaIsAnError() throws IOException {
        Files.writeString(root.resolve("Broken.java"), "class Broken { void run() { try { } catch ( } }");
        assertThatThrownBy(() -> CodingScan.catchProblems(Set.of(), null, root)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Broken.java");
    }

    private List<String> stringProblemsOf(String condition) throws IOException {
        // a comment at the end of the condition ends with its line
        Files.writeString(root.resolve("Sample.java"),
                "class Sample {\n    boolean check() {\n        return " + condition + "\n        ;\n    }\n}\n");
        return CodingScan.stringProblems(root);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7892")
    @ParameterizedTest
    @ValueSource(strings = {
        "value.equals(\"literal\")",
        "myObjects.equals(\"literal\")",
        "name().equalsIgnoreCase(\"literal\")",
        "value.equals(\n            /* a comment */ (\"literal\"))",
        "value.equals(\"a\" + \"b\")",
        "value.equals(prefix + \"b\")",
        "value == prefix + (\"a\" + suffix)",
        "value\n            // a comment\n            .equals(\"literal\")",
        "value == \"literal\"",
        "value == (\"literal\")",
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
        "\"literal\".equals(\"other\") && value.equals(other)",
        "log(\"value.equals(1) == \") // value.equals(\"literal\")"})
    @DisplayName("the string rule accepts a literal that is asked, Objects.equals, and the text of a literal or comment")
    void aStringComparisonThatIsSafeIsAccepted(String condition) throws IOException {
        assertThat(stringProblemsOf(condition)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8115")
    @Test
    @DisplayName("a text block ends at the quotes that no backslash stands before, so the code behind it is read")
    void anEscapedQuoteEndsNoTextBlock() throws IOException {
        Path file = root.resolve("Sample.java");
        Files.writeString(file, "String a = \"\"\"\n    one \\\"\"\" two \\\\\"\"\"; code(); // \"\"\" and more\nmore();\n");

        assertThat(CodingScan.strip(file)).isEqualTo("String a = \"\"; code();  \nmore();\n");
    }
}
