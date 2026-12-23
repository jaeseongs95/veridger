// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * The times of the last test run of each module, read from the result files that the test tasks write
 * ({@code <module>/build/test-results/<suite>/TEST-*.xml}, one per test class), and the summary of them: per module and suite the
 * classes, the tests, the time of the classes added up, and the time from the start of the first class to the end of the last
 * (the classes of a suite run in several JVMs at once, or at the same time in one, so the second is the time the suite took); then
 * the slowest classes. No Gradle type: the task {@link TestTimeSummary} hands it the folder of the repository.
 */
final class TestTimes {

    /** One test class of one run: the module, suite (the folder of its results), name, tests, and time. */
    record ClassRun(String module, String suite, String className, int tests, int failed, int skipped, Instant start,
            Duration time) {

        Instant end() {
            return start.plus(time);
        }
    }

    /** The classes of one suite of one module, added up. */
    record SuiteRun(String module, String suite, int classes, int tests, int failed, int skipped, Duration classTime, Duration wall) {
    }

    private TestTimes() {
    }

    /** The test classes of the last run of every module of the repository; none when no module has results. */
    static List<ClassRun> read(Path repository) {
        List<ClassRun> runs = new ArrayList<>();
        try (Stream<Path> modules = Files.list(repository)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path results = module.resolve("build").resolve("test-results");
                if (!Files.isDirectory(results)) {
                    continue;
                }
                try (Stream<Path> suites = Files.list(results)) {
                    for (Path suite : suites.filter(Files::isDirectory).sorted().toList()) {
                        try (Stream<Path> files = Files.list(suite)) {
                            for (Path file : files.filter(TestTimes::isResultFile).sorted().toList()) {
                                runs.add(readClass(module.getFileName().toString(), suite.getFileName().toString(), file));
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return runs;
    }

    private static boolean isResultFile(Path file) {
        String name = file.getFileName().toString();
        return name.startsWith("TEST-") && name.endsWith(".xml") && Files.isRegularFile(file);
    }

    /** The attributes of the testsuite element of one result file (the first element; the cases after it are not read). */
    static ClassRun readClass(String module, String suite, Path file) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // The files are written by Gradle, and still: no document type, no outside entity is ever loaded.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (InputStream in = Files.newInputStream(file)) {
            return readClass(module, suite, file, factory.createXMLStreamReader(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (XMLStreamException e) {
            throw new IllegalStateException("not a test result file: " + file, e);
        }
    }

    /** An {@link XMLStreamReader} has a close method but is no {@link AutoCloseable}. */
    private interface OpenReader extends AutoCloseable {

        @Override
        void close() throws XMLStreamException;
    }

    /** Reads the class and closes the reader; a failure to close it does not hide the failure to read. */
    static ClassRun readClass(String module, String suite, Path file, XMLStreamReader reader) throws XMLStreamException {
        try (OpenReader _ = reader::close) {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    if (!"testsuite".equals(reader.getLocalName())) {
                        break;
                    }
                    return new ClassRun(module, suite, attribute(reader, "name", file),
                            Integer.parseInt(attribute(reader, "tests", file)),
                            Integer.parseInt(attribute(reader, "failures", file)) + Integer.parseInt(attribute(reader, "errors", file)),
                            Integer.parseInt(attribute(reader, "skipped", file)),
                            Instant.parse(attribute(reader, "timestamp", file)),
                            Duration.ofNanos(Math.round(Double.parseDouble(attribute(reader, "time", file)) * 1e9)));
                }
            }
        }
        throw new IllegalStateException("not a test result file (no testsuite element first): " + file);
    }

    private static String attribute(XMLStreamReader reader, String name, Path file) {
        String value = reader.getAttributeValue(null, name);
        if (value == null) {
            throw new IllegalStateException("the test result file has no " + name + ": " + file);
        }
        return value;
    }

    /** The classes added up per module and suite, in the order of the modules and suites. */
    static List<SuiteRun> bySuite(List<ClassRun> runs) {
        Map<String, List<ClassRun>> groups = new LinkedHashMap<>();
        for (ClassRun run : runs) {
            groups.computeIfAbsent(run.module() + "\u0000" + run.suite(), _ -> new ArrayList<>()).add(run);
        }
        List<SuiteRun> suites = new ArrayList<>();
        for (List<ClassRun> group : groups.values()) {
            Instant first = group.stream().map(ClassRun::start).min(Comparator.naturalOrder()).orElseThrow();
            Instant last = group.stream().map(ClassRun::end).max(Comparator.naturalOrder()).orElseThrow();
            suites.add(new SuiteRun(group.getFirst().module(), group.getFirst().suite(), group.size(),
                    group.stream().mapToInt(ClassRun::tests).sum(), group.stream().mapToInt(ClassRun::failed).sum(),
                    group.stream().mapToInt(ClassRun::skipped).sum(),
                    group.stream().map(ClassRun::time).reduce(Duration.ZERO, Duration::plus), Duration.between(first, last)));
        }
        return suites;
    }

    /** The summary as text: a row per module and suite, the total, then the {@code slowest} slowest classes. */
    static String render(List<ClassRun> runs, int slowest) {
        if (runs.isEmpty()) {
            return "No test results: run the tests first (for example ./gradlew check testTimeSummary).\n";
        }
        List<SuiteRun> suites = bySuite(runs);
        StringBuilder text = new StringBuilder();
        String row = "%-22s %-20s %7s %7s %7s %12s %10s%n";
        text.append(String.format(Locale.ROOT, row, "module", "suite", "classes", "tests", "failed", "class time s", "wall s"));
        for (SuiteRun suite : suites) {
            text.append(String.format(Locale.ROOT, row, suite.module(), suite.suite(), suite.classes(), suite.tests(), suite.failed(),
                    seconds(suite.classTime()), seconds(suite.wall())));
        }
        text.append(String.format(Locale.ROOT, row, "total", "", suites.stream().mapToInt(SuiteRun::classes).sum(),
                suites.stream().mapToInt(SuiteRun::tests).sum(), suites.stream().mapToInt(SuiteRun::failed).sum(),
                seconds(suites.stream().map(SuiteRun::classTime).reduce(Duration.ZERO, Duration::plus)), ""));
        text.append(String.format(Locale.ROOT, "%nThe %d slowest classes:%n", Math.min(slowest, runs.size())));
        runs.stream().sorted(Comparator.comparing(ClassRun::time).reversed().thenComparing(ClassRun::className)).limit(slowest)
                .forEach(run -> text.append(String.format(Locale.ROOT, "%10s  %s:%s %s%n", seconds(run.time()), run.module(), run.suite(),
                        run.className())));
        return text.toString();
    }

    private static String seconds(Duration time) {
        return String.format(Locale.ROOT, "%.1f", time.toMillis() / 1000.0);
    }
}
