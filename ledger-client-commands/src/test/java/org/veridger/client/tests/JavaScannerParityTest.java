// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerJUnitDiscovery;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.adapter.junit5.VeridgerTestExecutionListener;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.ResultLine;
import org.veridger.testformat.TestRecord.TestLine;

/**
 * The scan of the Java sources finds the tests that JUnit does: the sources of this test are compiled, and the tests that the
 * scan reads from the text are compared with the ones that the JUnit adapter discovers in the classes and with the ones that its
 * listener writes for a run of them. If they differed, a test would lose its number whenever the other way was used.
 */
@VeridgerKind("UNIT")
class JavaScannerParityTest {

    private static final Map<String, String> SOURCES = new LinkedHashMap<>();

    static {
        SOURCES.put("src/test/java/demo/ShapesTest.java", """
                package demo;

                import java.util.List;
                import java.util.Map;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.api.extension.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.*;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class ShapesTest {

                    private static final String PREFIX = "SHOP-TC-UNIT-";

                    enum Color { RED }

                    static Stream<Arguments> values() {
                        return Stream.of(Arguments.of(List.of("a"), new int[][] {{1}}, Map.entry("k", 1L), Color.RED, new String[0]));
                    }

                    @Test
                    @VeridgerCase(PREFIX + "0001")
                    void plain() {
                        String text = "@Test void notATest() {}"; // @Test void norThis() {}
                        assert !text.isEmpty();
                    }

                    @ParameterizedTest
                    @MethodSource("values")
                    @VeridgerCase({"SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0003"})
                    void takes(List<String> items, final int[][] matrix, Map.Entry<String, Long> entry, Color color,
                            java.lang.String... rest) {
                    }

                    @RepeatedTest(2)
                    void repeated() {
                    }

                    // a node of a factory may name any source with its URI: the factory stays the test
                    @TestFactory
                    Stream<DynamicNode> dynamic() {
                        return Stream.of(DynamicTest.dynamicTest("one", () -> { }),
                                DynamicTest.dynamicTest("of a method", java.net.URI.create("method:demo.Closes#closes()"),
                                        () -> { }),
                                DynamicContainer.dynamicContainer("group",
                                        java.net.URI.create("classpath:/demo/elsewhere.txt"),
                                        Stream.of(DynamicTest.dynamicTest("two", () -> { }),
                                                DynamicContainer.dynamicContainer("inner",
                                                        Stream.of(DynamicTest.dynamicTest("three",
                                                                java.net.URI.create("class:demo.MemoryStoreTest"), () -> { }))))));
                    }

                    @TestTemplate
                    @ExtendWith(Twice.class)
                    @VeridgerCase("SHOP-TC-UNIT-0005")
                    void templated() {
                    }

                    static class Twice implements TestTemplateInvocationContextProvider {
                        @Override
                        public boolean supportsTestTemplate(ExtensionContext context) {
                            return true;
                        }

                        @Override
                        public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(
                                ExtensionContext context) {
                            return Stream.of(new TestTemplateInvocationContext() { }, new TestTemplateInvocationContext() { });
                        }
                    }

                    @Test
                    @Disabled("not now")
                    void switchedOff() {
                    }

                    @Nested
                    class Inner {
                        @Test
                        @VeridgerCase("SHOP-TC-UNIT-0004")
                        void isInner() {
                        }

                        @Nested
                        @Disabled
                        class Deeper {
                            @Test
                            void isDeeper() {
                            }
                        }
                    }

                    static class Own {
                        @Test
                        void standsAlone() {
                        }
                    }
                }
                """);
        SOURCES.put("src/test/java/demo/base/StoreContract.java", """
                package demo.base;

                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                import org.veridger.adapter.junit5.*;

                @VeridgerKind("INT")
                public abstract class StoreContract<T, N extends Number> {
                    @Test @VeridgerCase("SHOP-TC-INT-0001") public void roundTrips() { }
                    @Test public void isReplaced() { }
                    @ParameterizedTest @ValueSource(ints = 1) public <C extends Comparable<C>> void sorts(C one) { }
                    @ParameterizedTest @ValueSource(ints = 1) public void counts(N number) { }
                    @Nested public class WhenEmpty { @Test public void hasNothing() { } }
                }
                """);
        SOURCES.put("src/test/java/demo/DiskStoreTest.java", """
                package demo;

                import demo.base.*;
                import org.junit.jupiter.api.*;

                class DiskStoreTest extends StoreContract<String, Integer> {
                    @Test @Override public void isReplaced() { }
                }
                """);
        SOURCES.put("src/test/java/demo/MemoryStoreTest.java", """
                package demo;

                import org.junit.jupiter.api.Disabled;

                @Disabled
                class MemoryStoreTest extends demo.base.StoreContract<String, Integer> implements Closes {
                }
                """);
        SOURCES.put("src/test/java/demo/Closes.java", """
                package demo;

                interface Closes {
                    @org.junit.jupiter.api.Test default void closes() { }
                }
                """);
    }

    @TempDir
    Path root;

    private static String describe(TestEntry test) {
        return describe(test.name(), String.valueOf(test.caseKind()), test.caseIds(), String.valueOf(test.framework()),
                String.valueOf(test.path()), test.disabled());
    }

    private static String describe(TestLine test) {
        return describe(test.name(), test.caseKind(), test.caseIds(), String.valueOf(test.framework()),
                String.valueOf(test.path()), test.disabled());
    }

    private static String describe(String name, String kind, List<String> caseIds, String framework, String path,
            boolean disabled) {
        return String.join(" | ", name, kind, caseIds.toString(), framework, path, disabled ? "disabled" : "enabled");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7535")
    @Test
    @DisplayName("the scan, the discovery and the run of the same Java tests give the same names, kinds, numbers, paths and disabled "
            + "state, and the results are those of the numbers")
    void theScanFindsTheTestsAsJUnitDoes() throws Exception {
        TestCollection scanned = new TestCollection();
        new JavaTestFinder(SOURCES.entrySet().stream().map(file -> JavaSourceFile.parse(file.getValue(), file.getKey())).toList())
                .addTo(scanned, null);
        Path classes = compile();
        Path discovered = root.resolve("discovered.ndjson");
        Path manifest = root.resolve("manifest.ndjson");
        Path results = root.resolve("results.ndjson");

        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, before)) {
            thread.setContextClassLoader(loader);
            VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, "--root=" + root, "--classpath-root=" + classes });
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                            .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                            .configurationParameter(VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest.toString())
                            .configurationParameter(VeridgerTestExecutionListener.PROP_RESULTS_OUT, results.toString())
                            .configurationParameter(VeridgerTestExecutionListener.PROP_PROJECT_ROOT, root.toString())
                            // the JVM of this test may run with the adapter itself: a blank setting stands before its own one
                            .configurationParameter(VeridgerTestExecutionListener.PROP_PARTS_DIR, "")
                            .configurationParameter(VeridgerTestExecutionListener.PROP_SOURCE_ROOTS, "")
                            .configurationParameter(VeridgerTestExecutionListener.PROP_SUITE, "")
                            .selectors(DiscoverySelectors.selectClasspathRoots(Set.of(classes))).build());
        } finally {
            thread.setContextClassLoader(before);
        }

        assertThat(scanned.problems(true)).isEmpty();
        List<String> expected = scanned.tests().stream().map(JavaScannerParityTest::describe).toList();
        assertThat(scanned.tests()).extracting(TestEntry::name).contains(
                "demo.ShapesTest.takes(List, int[][], Entry, Color, String[])", "demo.ShapesTest$Inner$Deeper.isDeeper()",
                "demo.ShapesTest$Own.standsAlone()", "demo.base.StoreContract.sorts(Comparable)",
                "demo.base.StoreContract.counts(Number)", "demo.base.StoreContract$WhenEmpty.hasNothing()",
                "demo.DiskStoreTest.isReplaced()", "demo.Closes.closes()", "demo.ShapesTest.dynamic()",
                "demo.ShapesTest.templated()").hasSize(16);
        assertThat(tests(discovered)).as("discovery").containsExactlyInAnyOrderElementsOf(expected);
        assertThat(tests(manifest)).as("manifest of the run").containsExactlyInAnyOrderElementsOf(expected);
        Set<String> numbers = new TreeSet<>();
        scanned.tests().forEach(test -> numbers.addAll(test.caseIds()));
        assertThat(records(results).stream().filter(ResultLine.class::isInstance).map(ResultLine.class::cast)
                .map(ResultLine::caseId)).as("results of the run").containsExactlyInAnyOrderElementsOf(numbers);
    }

    private Path compile() throws IOException {
        Path classes = Files.createDirectory(root.resolve("classes"));
        List<String> arguments = new ArrayList<>(List.of("-proc:none", "-encoding", "UTF-8",
                "-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        for (Map.Entry<String, String> source : SOURCES.entrySet()) {
            Path file = root.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            arguments.add(Files.writeString(file, source.getValue(), StandardCharsets.UTF_8).toString());
        }
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)))
                .as("exit of the compiler").isZero();
        return classes;
    }

    private static List<String> tests(Path file) throws IOException {
        return records(file).stream().filter(TestLine.class::isInstance).map(TestLine.class::cast)
                .map(JavaScannerParityTest::describe).toList();
    }

    private static List<TestRecord> records(Path file) throws IOException {
        List<TestRecord> records = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file)) {
            TestNdjsonReader.read(in, records::add);
        }
        return records;
    }
}
