// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.adapter.junit5.VeridgerJUnitDiscovery;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;

/**
 * The scanner of the Java sources names a test as JUnit does: the sources of this test are compiled, and the cases that the
 * scanner reads from the text are compared with the ones that the JUnit adapter discovers in the classes and with the results
 * that its listener writes for a run of them. A case that two of the three named differently would be two cases on the server.
 */
class JavaScannerParityTest {

    private static final String KIND_MAP = "src/integration/** = INT\n** = UNIT\n";
    private static final String SHAPES = "src/test/java/demo/ShapesTest.java";
    private static final String INHERITED_KIND = "src/integration/java/demo/PaymentsTest.java";

    private static final String SHAPES_SOURCE = """
            package demo;

            import java.util.List;
            import java.util.Map;
            import java.util.stream.Stream;
            import org.junit.jupiter.api.Disabled;
            import org.junit.jupiter.api.DynamicTest;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.RepeatedTest;
            import org.junit.jupiter.api.Tag;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.TestFactory;
            import org.junit.jupiter.params.ParameterizedTest;
            import org.junit.jupiter.params.provider.Arguments;
            import org.junit.jupiter.params.provider.MethodSource;
            import org.junit.jupiter.params.provider.ValueSource;
            import org.veridger.adapter.junit5.VeridgerCase;

            @Tag("shapes")
            class ShapesTest {

                enum Color { RED }

                static Stream<Arguments> values() {
                    return Stream.of(Arguments.of(List.of("a"), new int[][] {{1}}, Map.entry("k", 1L), Color.RED, new String[0]));
                }

                @Test
                void plain() {
                    String text = "@Test void notATest() {}"; // @Test void norThis() {}
                    assert !text.isEmpty();
                }

                @ParameterizedTest
                @MethodSource("values")
                void takes(List<String> items, final int[][] matrix, Map.Entry<String, Long> entry, Color color,
                        java.lang.String... rest) {
                }

                @ParameterizedTest
                @ValueSource(ints = {1, 2})
                @Tag("slow")
                void invokedTwice(int value) {
                }

                @RepeatedTest(2)
                void repeated() {
                }

                @TestFactory
                Stream<DynamicTest> dynamic() {
                    return Stream.of(DynamicTest.dynamicTest("one", () -> { }), DynamicTest.dynamicTest("two", () -> { }));
                }

                @Test
                @Disabled("not now")
                void switchedOff() {
                }

                @Test
                @VeridgerCase(testRef = "shared::login")
                void declaresItsKey() {
                }

                @Nested
                class Inner {
                    @Test
                    void isInner() {
                    }

                    @Nested
                    class Deeper {
                        @Test
                        void isDeeper() {
                        }
                    }
                }
            }
            """;

    private static final String INHERITED_KIND_SOURCE = """
            package demo;

            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.veridger.adapter.junit5.VeridgerCase;

            class PaymentsTest {
                @Test
                void pays() {
                }

                @Nested
                @VeridgerCase(kind = "SEC")
                class Refusals {
                    @Test
                    void refusesExpiredCard() {
                    }

                    @Test
                    @VeridgerCase(kind = "E2E")
                    void refusesStolenCard() {
                    }
                }
            }
            """;

    @TempDir
    Path root;

    /** What a sync matches or changes a case by, as each of the three gives it. */
    private record Named(String testRef, String kind, @Nullable List<String> tags, boolean disabled) {

        static Named of(CaseLine line) {
            return new Named(line.testRef().value(), line.caseKind(), line.tags(), line.disabled());
        }
    }

    @Test
    @DisplayName("the scanner, the discovery and the run of the same Java tests give the same test_ref, kind, tags and disabled state, and the results name the same cases")
    void theScannerNamesTheCasesAsJUnitDoes() throws Exception {
        Files.writeString(root.resolve(TestKindMap.FILE_NAME), KIND_MAP, StandardCharsets.UTF_8);
        List<Named> scanned = new ArrayList<>(scan(SHAPES, SHAPES_SOURCE));
        scanned.addAll(scan(INHERITED_KIND, INHERITED_KIND_SOURCE));
        Path classes = compile(List.of(write(SHAPES, SHAPES_SOURCE), write(INHERITED_KIND, INHERITED_KIND_SOURCE)));
        Path discovered = root.resolve("discovered.ndjson");
        Path manifest = root.resolve("manifest.ndjson");
        Path results = root.resolve("results.ndjson");

        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, before)) {
            thread.setContextClassLoader(loader);
            VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, "--root=" + root,
                    "--source-roots=src/test/java,src/integration/java", "--classpath-root=" + classes });
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                            .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                            .selectors(DiscoverySelectors.selectClasspathRoots(Set.of(classes))).build(),
                    new VeridgerTestExecutionListener(new VeridgerTestExecutionListener.Config(manifest.toString(),
                            results.toString(), root, null, null, null,
                            List.of("src/test/java", "src/integration/java")), System::nanoTime));
        } finally {
            thread.setContextClassLoader(before);
        }

        assertThat(scanned).extracting(Named::testRef).containsExactlyInAnyOrder(
                "demo.ShapesTest.plain()",
                "demo.ShapesTest.takes(List, int[][], Entry, Color, String[])",
                "demo.ShapesTest.invokedTwice(int)",
                "demo.ShapesTest.repeated()",
                "demo.ShapesTest.dynamic()",
                "demo.ShapesTest.switchedOff()",
                "shared::login",
                "demo.ShapesTest$Inner.isInner()",
                "demo.ShapesTest$Inner$Deeper.isDeeper()",
                "demo.PaymentsTest.pays()",
                "demo.PaymentsTest$Refusals.refusesExpiredCard()",
                "demo.PaymentsTest$Refusals.refusesStolenCard()");
        assertThat(cases(discovered)).as("discovery").containsExactlyInAnyOrderElementsOf(scanned);
        assertThat(cases(manifest)).as("manifest of the run").containsExactlyInAnyOrderElementsOf(scanned);
        assertThat(records(results).stream().filter(ResultLine.class::isInstance).map(ResultLine.class::cast)
                .map(result -> Objects.requireNonNull(result.testRef()).value())).as("results of the run")
                .containsExactlyInAnyOrderElementsOf(scanned.stream().map(Named::testRef).toList());
    }

    private static List<Named> scan(String path, String source) {
        TestKindMap kinds = TestKindMap.parse(KIND_MAP);
        return JavaSourceTestScanner.scan(source, path).stream()
                .map(found -> Named.of(found.toCaseLine(null, kinds, 2L))).toList();
    }

    private Path write(String path, String source) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    private Path compile(List<Path> sources) throws IOException {
        Path classes = Files.createDirectory(root.resolve("classes"));
        List<String> arguments = new ArrayList<>(List.of("-proc:none", "-encoding", "UTF-8",
                "-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        sources.forEach(source -> arguments.add(source.toString()));
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)))
                .as("exit of the compiler").isZero();
        return classes;
    }

    private static List<Named> cases(Path file) throws IOException {
        return records(file).stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast).map(Named::of).toList();
    }

    private static List<TestRecord> records(Path file) throws IOException {
        List<TestRecord> records = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file)) {
            TestNdjsonReader.read(in, records::add);
        }
        return records;
    }
}
