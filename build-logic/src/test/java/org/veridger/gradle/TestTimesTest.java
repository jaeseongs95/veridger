// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class TestTimesTest {

    private static void result(Path repository, String module, String suite, String className, int tests, int failures, int errors,
            int skipped, String timestamp, String time) throws IOException {
        Path folder = Files.createDirectories(repository.resolve(module).resolve("build/test-results").resolve(suite));
        Files.writeString(folder.resolve("TEST-" + className + ".xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="%s" tests="%d" skipped="%d" failures="%d" errors="%d" timestamp="%s" hostname="h" time="%s">
                  <properties/>
                  <testcase name="a" classname="%s" time="0.1"/>
                </testsuite>
                """.formatted(className, tests, skipped, failures, errors, timestamp, time, className), StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8169")
    @Test
    @DisplayName("the result files of every module and suite are read: name, tests, failures and errors together, skipped, start and time")
    void readsTheResultFiles(@TempDir Path repository) throws IOException {
        result(repository, "ledger-b", "test", "org.B", 3, 1, 1, 1, "2026-12-18T04:00:00.500Z", "2.25");
        result(repository, "ledger-a", "integrationTest", "org.A", 7, 0, 0, 0, "2026-12-18T04:00:01Z", "10.0");
        Files.createDirectories(repository.resolve("ledger-c/build"));
        Files.writeString(Files.createDirectories(repository.resolve("ledger-a/build/test-results/integrationTest/binary"))
                .resolve("results.bin"), "x");
        Files.writeString(repository.resolve("ledger-a/build/test-results/integrationTest/output.txt"), "x");

        List<TestTimes.ClassRun> runs = TestTimes.read(repository);

        assertThat(runs).containsExactly(
                new TestTimes.ClassRun("ledger-a", "integrationTest", "org.A", 7, 0, 0, Instant.parse("2026-12-18T04:00:01Z"),
                        Duration.ofSeconds(10)),
                new TestTimes.ClassRun("ledger-b", "test", "org.B", 3, 2, 1, Instant.parse("2026-12-18T04:00:00.500Z"),
                        Duration.ofMillis(2250)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8170")
    @Test
    @DisplayName("a suite adds up the time of its classes and takes as its wall time the span from the first start to the last end")
    void aSuiteAddsUpItsClasses() {
        Instant start = Instant.parse("2026-12-18T04:00:00Z");
        List<TestTimes.SuiteRun> suites = TestTimes.bySuite(List.of(
                new TestTimes.ClassRun("m", "test", "A", 2, 0, 0, start, Duration.ofSeconds(4)),
                new TestTimes.ClassRun("m", "test", "B", 3, 1, 1, start.plusSeconds(1), Duration.ofSeconds(5)),
                new TestTimes.ClassRun("m", "integrationTest", "C", 1, 0, 0, start.plusSeconds(30), Duration.ofSeconds(2)),
                new TestTimes.ClassRun("n", "test", "D", 1, 0, 0, start, Duration.ofSeconds(1))));

        assertThat(suites).containsExactly(
                new TestTimes.SuiteRun("m", "test", 2, 5, 1, 1, Duration.ofSeconds(9), Duration.ofSeconds(6)),
                new TestTimes.SuiteRun("m", "integrationTest", 1, 1, 0, 0, Duration.ofSeconds(2), Duration.ofSeconds(2)),
                new TestTimes.SuiteRun("n", "test", 1, 1, 0, 0, Duration.ofSeconds(1), Duration.ofSeconds(1)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8171")
    @Test
    @DisplayName("the summary has a row per module and suite, the total, and the slowest classes, slowest first, as many as asked")
    void theSummaryNamesTheSlowestClasses() {
        Instant start = Instant.parse("2026-12-18T04:00:00Z");
        String text = TestTimes.render(List.of(
                new TestTimes.ClassRun("ledger-cli", "test", "org.Fast", 2, 0, 0, start, Duration.ofMillis(1200)),
                new TestTimes.ClassRun("ledger-cli", "processTest", "org.Slow", 3, 1, 0, start, Duration.ofMillis(42_500)),
                new TestTimes.ClassRun("ledger-cli", "processTest", "org.Middle", 1, 0, 0, start.plusSeconds(1), Duration.ofSeconds(5))), 2);

        assertThat(text.lines().toList()).containsSubsequence(
                "module                 suite                classes   tests  failed class time s     wall s",
                "ledger-cli             test                       1       2       0          1.2        1.2",
                "ledger-cli             processTest                2       4       1         47.5       42.5",
                "total                                             3       6       1         48.7           ",
                "The 2 slowest classes:",
                "      42.5  ledger-cli:processTest org.Slow",
                "       5.0  ledger-cli:processTest org.Middle");
        assertThat(text).doesNotContain("org.Fast\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8172")
    @Test
    @DisplayName("with no results the summary says how to get them, and a file that is not a test result is refused with its name")
    void noResultsAndBrokenFiles(@TempDir Path repository) throws IOException {
        assertThat(TestTimes.render(TestTimes.read(repository), 5)).startsWith("No test results");

        Path broken = Files.createDirectories(repository.resolve("ledger-x/build/test-results/test")).resolve("TEST-x.xml");
        Files.writeString(broken, "<other/>");
        assertThatThrownBy(() -> TestTimes.read(repository)).hasMessageContaining("TEST-x.xml");
        Files.writeString(broken, "<testsuite name=\"x\"/>");
        assertThatThrownBy(() -> TestTimes.read(repository)).hasMessageContaining("tests").hasMessageContaining("TEST-x.xml");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8173")
    @Test
    @DisplayName("when a result file cannot be read and its reader cannot be closed either, the failure to read is thrown with that of the close attached")
    void aFailedCloseDoesNotHideTheFailureToRead() {
        XMLStreamException unreadable = new XMLStreamException("unreadable");
        XMLStreamException notClosed = new XMLStreamException("not closed");
        XMLStreamReader reader = (XMLStreamReader) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {XMLStreamReader.class}, (_, method, _) -> {
                    throw "close".equals(method.getName()) ? notClosed : unreadable;
                });

        assertThatThrownBy(() -> TestTimes.readClass("m", "test", Path.of("TEST-x.xml"), reader)).isSameAs(unreadable);
        assertThat(unreadable.getSuppressed()).containsExactly(notClosed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8174")
    @Test
    @DisplayName("the document type that a result file names is never loaded: an attribute that only it would give is missing")
    void noOutsideDocumentType(@TempDir Path repository) throws IOException {
        Path outside = Files.writeString(repository.resolve("outside.dtd"), "<!ATTLIST testsuite tests CDATA \"12\">");
        Path file = Files.createDirectories(repository.resolve("ledger-x/build/test-results/test")).resolve("TEST-x.xml");
        Files.writeString(file, "<?xml version=\"1.0\"?>\n<!DOCTYPE testsuite SYSTEM \"" + outside.toUri() + "\">\n"
                + "<testsuite name=\"x\" skipped=\"0\" failures=\"0\" errors=\"0\" "
                + "timestamp=\"2026-12-18T04:00:00Z\" time=\"1\"/>");

        assertThatThrownBy(() -> TestTimes.read(repository)).hasMessageContaining("has no tests");
    }
}
