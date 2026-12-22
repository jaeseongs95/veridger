// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.application.tests.ingest.TestRecord.ResultLine;

/**
 * The discovery and the listener name a test by the same {@code test_ref}, whatever the number of its invocations: a
 * plan made from the discovered manifest holds every result the listener writes for the same classes, so the server takes
 * the results of a run (it refuses an upload that names a {@code test_ref} the plan does not hold).
 */
class TestRefEquivalenceTest {

    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    @TempDir
    Path tmp;

    /** Runs the template it extends twice. */
    static final class TwoInvocations implements TestTemplateInvocationContextProvider {
        @Override
        public boolean supportsTestTemplate(ExtensionContext context) {
            return true;
        }

        @Override
        public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(ExtensionContext context) {
            return Stream.of(invocation("first"), invocation("second"));
        }

        private static TestTemplateInvocationContext invocation(String name) {
            return new TestTemplateInvocationContext() {
                @Override
                public String getDisplayName(int invocationIndex) {
                    return name;
                }
            };
        }
    }

    @Tag("veridger-fixture")
    static class InvocationTestCase {

        @ParameterizedTest
        @ValueSource(ints = { 1, 2 })
        void parameterized(int value) {
            assertThat(value).isPositive();
        }

        @ParameterizedTest
        @ValueSource(strings = { "a", "b" })
        @VeridgerCase(testRef = "custom.param.ref")
        void declaresItsRef(String value) {
            assertThat(value).isNotBlank();
        }

        @RepeatedTest(2)
        void repeated() {
            assertThat(true).isTrue();
        }

        @TestFactory
        Stream<DynamicNode> dynamicTree() {
            return Stream.of(
                    dynamicContainer("group", Stream.of(dynamicTest("inner", () -> assertThat(1).isOne()))),
                    dynamicTest("outer", () -> assertThat(1 + 1).isEqualTo(2)));
        }

        @TestFactory
        Stream<DynamicNode> dynamicOfFilesAndClasses() {
            return Stream.of(
                    dynamicContainer("a file", URI.create("file:///veridger-fixture/cases.csv"), Stream.of(dynamicTest("a row",
                            URI.create("classpath:/veridger-fixture/cases.csv?line=2"), () -> assertThat(1).isOne()))),
                    dynamicTest("a class", URI.create("class:java.lang.String"), () -> assertThat(1).isOne()));
        }

        @TestFactory
        @VeridgerCase(testRef = "custom.factory.ref")
        Stream<DynamicNode> dynamicOfOtherMethods() {
            return Stream.of(
                    dynamicTest("another method", URI.create("method:java.lang.String#isEmpty()"),
                            () -> assertThat(1).isOne()),
                    dynamicTest("a page", URI.create("https://example.com/cases/1"), () -> assertThat(1).isOne()));
        }

        @TestTemplate
        @ExtendWith(TwoInvocations.class)
        void template() {
            assertThat(true).isTrue();
        }

        @Nested
        class Inner {
            @TestFactory
            Stream<DynamicNode> nestedDynamic() {
                return Stream.of(
                        dynamicTest("a class", URI.create("class:java.lang.String"), () -> assertThat(1).isOne()),
                        dynamicTest("a file", URI.create("file:///veridger-fixture/cases.csv"), () -> assertThat(1).isOne()));
            }

            @ParameterizedTest
            @ValueSource(ints = { 3, 4 })
            void nestedParameterized(int value) {
                assertThat(value).isGreaterThan(2);
            }

            @Test
            void plain() {
                assertThat(true).isTrue();
            }
        }
    }

    @Test
    @DisplayName("Parameterized, repeated, dynamic, template and nested tests get the same test_ref from the discovery and from the listener, without an invocation suffix")
    void discoveryAndListenerNameEveryInvocationAlike() throws Exception {
        Files.writeString(tmp.resolve(TestKindMap.FILE_NAME), "** = UNIT\n", StandardCharsets.UTF_8);
        Path discovered = tmp.resolve("discovered.ndjson");
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        VeridgerJUnitDiscovery.run(new String[] { "--out=" + discovered, "--root=" + tmp,
                "--select-class=" + InvocationTestCase.class.getName() });
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                .configurationParameter(PARALLEL_ENABLED, "false")
                .selectors(DiscoverySelectors.selectClass(InvocationTestCase.class)).build(),
                new VeridgerTestExecutionListener(new VeridgerTestExecutionListener.Config(manifest.toString(),
                        results.toString(), tmp, null, null, null, List.of()), () -> 0L));

        String suite = InvocationTestCase.class.getName();
        Set<String> discoveredRefs = caseRefs(discovered);
        assertThat(discoveredRefs).containsExactlyInAnyOrder(
                suite + ".parameterized(int)",
                "custom.param.ref",
                suite + ".repeated()",
                suite + ".dynamicTree()",
                suite + ".dynamicOfFilesAndClasses()",
                "custom.factory.ref",
                suite + ".template()",
                InvocationTestCase.Inner.class.getName() + ".nestedDynamic()",
                InvocationTestCase.Inner.class.getName() + ".nestedParameterized(int)",
                InvocationTestCase.Inner.class.getName() + ".plain()");
        assertThat(caseRefs(manifest)).isEqualTo(discoveredRefs);
        List<ResultLine> ran = VeridgerTestExecutionListenerTest.parseWithVeridger(results).stream()
                .filter(ResultLine.class::isInstance).map(ResultLine.class::cast).toList();
        assertThat(ran).extracting(r -> Objects.requireNonNull(r.testRef()).value())
                .containsExactlyInAnyOrderElementsOf(discoveredRefs);
        assertThat(ran).filteredOn(r -> !Objects.requireNonNull(r.testRef()).value().endsWith(".plain()"))
                .as("every invocation is an attempt of its test_ref")
                .allSatisfy(r -> assertThat(r.attempts()).isEqualTo(2));
    }

    private static Set<String> caseRefs(Path file) throws Exception {
        List<TestRecord> records = VeridgerTestExecutionListenerTest.parseWithVeridger(file);
        return records.stream().filter(CaseLine.class::isInstance).map(CaseLine.class::cast)
                .map(c -> c.testRef().value()).collect(Collectors.toSet());
    }
}
