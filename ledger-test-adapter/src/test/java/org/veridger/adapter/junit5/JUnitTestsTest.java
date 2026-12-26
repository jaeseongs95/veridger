// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Serial;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.OutputDirectoryCreator;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.FileSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestPlan;

/** How the tests of engines other than Jupiter, and of classes that cannot be loaded, are read. */
@VeridgerKind("UNIT")
class JUnitTestsTest {

    @TempDir
    Path tmp;

    /** A source of a test that no engine of JUnit gives. */
    private static final class UnknownSource implements TestSource {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final class Node extends AbstractTestDescriptor {
        private final Type type;

        Node(TestDescriptor parent, String segment, String displayName, Type type, @Nullable TestSource source) {
            super(parent.getUniqueId().append(segment, displayName), displayName, source);
            this.type = type;
            parent.addChild(this);
        }

        @Override
        public Type getType() {
            return type;
        }
    }

    @Disabled("switched off")
    static class DisabledTestCase {
    }

    private final EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("other"), "Other engine");
    private final TestCollection collection = new TestCollection();

    private TestEntry add(TestDescriptor test) {
        TestPlan plan = TestPlan.from(false, Set.of(engine), new ConfigurationParameters() {
            @Override
            public Optional<String> get(String key) {
                return Optional.empty();
            }

            @Override
            public Optional<Boolean> getBoolean(String key) {
                return Optional.empty();
            }

            @Override
            public Set<String> keySet() {
                return Set.of();
            }
        }, new OutputDirectoryCreator() {
            @Override
            public Path getRootDirectory() {
                return tmp;
            }

            @Override
            public Path createOutputDirectory(TestDescriptor descriptor) {
                return tmp;
            }
        });
        return new JUnitTests(tmp, List.of("../escape", "src"), "other", collection)
                .add(plan.getTestIdentifier(test.getUniqueId()), plan);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7257")
    @Test
    @DisplayName("A test of a file is named by the file and its display names, and without a class around it its kind is missing")
    void aTestOfAFile() throws IOException {
        Path feature = Files.writeString(tmp.resolve("cart.feature"), "Feature: cart\n");
        Node file = new Node(engine, "feature", "Cart", TestDescriptor.Type.CONTAINER, FileSource.from(feature.toFile()));
        Node scenario = new Node(file, "scenario", "Adds an item", TestDescriptor.Type.TEST, new UnknownSource());

        TestEntry test = add(scenario);

        assertThat(test.name()).isEqualTo("cart.feature > Cart > Adds an item");
        assertThat(test.path()).isEqualTo("cart.feature");
        assertThat(test.caseKind()).isNull();
        assertThat(collection.problems(false)).isEmpty();
        assertThat(collection.problems(true)).singleElement().asString()
                .contains("cart.feature > Cart > Adds an item", "kind of the test is missing");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7258")
    @Test
    @DisplayName("A test without a method has the kind and the switch of the class around it")
    void aTestBelowAClass() {
        Node type = new Node(engine, "class", "Disabled", TestDescriptor.Type.CONTAINER, ClassSource.from(DisabledTestCase.class));
        Node leaf = new Node(type, "test", "leaf", TestDescriptor.Type.TEST, null);

        TestEntry test = add(leaf);

        assertThat(test.name()).isEqualTo(DisabledTestCase.class.getName() + " > leaf");
        assertThat(test.caseKind()).isEqualTo("UNIT");
        assertThat(test.disabled()).isTrue();
        assertThat(test.path()).isEqualTo("org/veridger/adapter/junit5/JUnitTestsTest.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7259")
    @Test
    @DisplayName("A method whose class cannot be loaded keeps its name, has no number and misses its kind")
    void aMethodThatCannotBeLoaded() {
        Node ghost = new Node(engine, "method", "ghost()", TestDescriptor.Type.TEST,
                MethodSource.from("no.such.GhostTest", "ghost", "int, java.util.List"));

        TestEntry test = add(ghost);

        assertThat(test.name()).isEqualTo("no.such.GhostTest.ghost(int, List)");
        assertThat(test.path()).isEqualTo("no/such/GhostTest.java");
        assertThat(test.caseIds()).isEmpty();
        assertThat(collection.problems(true)).singleElement().asString().contains("no.such.GhostTest.ghost(int, List)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7260")
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "null", value = {
            "null | ''",
            "'  ' | ''",
            "int | int",
            "java.util.List, demo.Cart$Item | List, Item",
            "[I, [[J, [Ljava.lang.String; | int[], long[][], String[]",
            "[Z, [B, [C, [D, [F, [S | boolean[], byte[], char[], double[], float[], short[]",
            "java.lang.String[] | String[]" })
    @DisplayName("The parameters of a method are named by the simple names of their types")
    void parameters(@Nullable String types, String expected) {
        assertThat(JUnitTests.simpleParameterList(types)).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7261")
    @Test
    @DisplayName("A list of source folders without a name is the list of the usual ones")
    void sourceRoots() {
        for (String blank : new @Nullable String[] { null, "  ", " , ," }) {
            assertThat(JUnitTests.parseSourceRoots(blank)).isEqualTo(JUnitTests.DEFAULT_SOURCE_ROOTS);
        }
        assertThat(JUnitTests.parseSourceRoots(" a/b , c ")).containsExactly("a/b", "c");
    }
}
