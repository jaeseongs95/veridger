// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.tests.JavaTestFinder.JavaTest;

/**
 * Which methods of a set of Java sources are tests, which classes run them, and what is wrong with what they declare. The shared
 * rules are tested with the contract vectors, and the agreement with JUnit by {@link JavaScannerParityTest}.
 */
@VeridgerKind("UNIT")
class JavaTestFinderTest {

    /** The files, given as a path and its source in turn. */
    private static List<JavaSourceFile> files(String... pathsAndSources) {
        List<JavaSourceFile> files = new ArrayList<>();
        for (int i = 0; i < pathsAndSources.length; i += 2) {
            files.add(JavaSourceFile.parse(pathsAndSources[i + 1], pathsAndSources[i]));
        }
        return files;
    }

    private static TestCollection scan(String... pathsAndSources) {
        TestCollection collection = new TestCollection();
        new JavaTestFinder(files(pathsAndSources)).addTo(collection, null);
        return collection;
    }

    /** Each test as its name, its kind and, when it is switched off, a mark; there must be no problem. */
    private static List<String> tests(String... pathsAndSources) {
        TestCollection found = scan(pathsAndSources);
        assertThat(found.problems(true)).isEmpty();
        return found.tests().stream().map(test -> test.name() + " " + test.caseKind() + (test.disabled() ? " disabled" : ""))
                .toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7544")
    @Test
    @DisplayName("the framework comes from the test annotation: TestNG by import or by qualified name, else JUnit")
    void theFrameworkComesFromTheTestAnnotation() {
        String body = " @VeridgerKind(\"UNIT\") class A { @Test void x() {} @org.testng.annotations.Test void y() {} "
                + "@org.junit.jupiter.api.Test void z() {} }";
        assertThat(scan("A.java", "import org.junit.Test; import org.testng.Assert;" + body).tests())
                .extracting(TestEntry::framework).containsExactly("junit5", "testng", "junit5");
        for (String imported : List.of("Test", "*")) {
            assertThat(scan("A.java", "import org.testng.annotations." + imported + ";" + body).tests())
                    .extracting(TestEntry::framework).containsExactly("testng", "testng", "junit5");
        }
        TestCollection named = new TestCollection();
        new JavaTestFinder(files("A.java", body)).addTo(named, "spock");
        assertThat(named.tests()).extracting(TestEntry::framework).containsOnly("spock");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7545")
    @Test
    @DisplayName("a method that a run would not find is no test: private, static, without a body, of a private class or of an inner "
            + "class that is not @Nested")
    void whatNoRunFindsIsNoTest() {
        assertThat(tests("A.java", """
                @VeridgerKind("UNIT") class A {
                    @Test private void hidden() {}
                    @Test static void ofTheClass() {}
                    void plain() {}
                    @BeforeEach void setUp() {}
                    @Test void runs() {}
                    class Inner { @Test void inner() {} }
                    @Nested class Nested1 { @Test void nested() {} }
                    static class Own { @Test void own() {} }
                    private static class Hidden { @Test void hidden() {} }
                }
                """)).containsExactly("A.runs() UNIT", "A$Nested1.nested() UNIT", "A$Own.own() UNIT");
        assertThat(tests("I.java", "interface I { @Test void declared(); } @VeridgerKind(\"UNIT\") class C implements I "
                + "{ public void declared() {} }")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7546")
    @Test
    @DisplayName("a method with a test case number is a test whatever annotation makes the framework run it")
    void aNumberMakesATest() {
        assertThat(scan("A.java", "@VeridgerKind(\"UNIT\") class A { @FastTest @VeridgerCase(\"SHOP-TC-UNIT-0001\") void a() {} }")
                .tests()).singleElement().satisfies(test -> assertThat(test.caseIds()).containsExactly("SHOP-TC-UNIT-0001"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7547")
    @Test
    @DisplayName("a test is disabled when every class that runs it is, by an annotation on the method, the class or a class around")
    void disabledTests() {
        assertThat(tests("A.java", """
                @VeridgerKind("UNIT") class A {
                    @Test @Disabled("later") void method() {}
                    @Ignore @Test void ignored() {}
                    @Test(enabled = false) void notEnabled() {}
                    @Test(enabled = true) void enabled() {}
                    @Disabled @Nested class In { @Nested class Deep { @Test void deep() {} } }
                }
                @VeridgerKind("UNIT") abstract class Base { @Test void inherited() {} }
                @Disabled class Off extends Base { @Test void off() {} }
                class On extends Base { @Test void on() {} }
                """)).containsExactly("A.method() UNIT disabled", "A.ignored() UNIT disabled", "A.notEnabled() UNIT disabled",
                "A.enabled() UNIT", "A$In$Deep.deep() UNIT disabled", "Base.inherited() UNIT", "Off.off() UNIT disabled",
                "On.on() UNIT");
    }

    static Stream<Arguments> waysToNameASuperclass() {
        String base = "package demo.base; @VeridgerKind(\"E2E\") abstract public class Base { @Test public void t() {} "
                + "public static abstract class In { @Test public void in() {} } }";
        return Stream.of(
                Arguments.of("an import", base, "package demo; import demo.base.Base; %s extends Base {}", "demo.base.Base.t()"),
                Arguments.of("an import of the package", base, "package demo; import demo.base.*; %s extends Base {}",
                        "demo.base.Base.t()"),
                Arguments.of("the qualified name", base, "package demo; %s extends demo.base.Base {}", "demo.base.Base.t()"),
                Arguments.of("the package of both", base, "package demo.base; %s extends Base {}", "demo.base.Base.t()"),
                Arguments.of("a type in an imported one", base, "package demo; import demo.base.Base; %s extends Base.In {}",
                        "demo.base.Base$In.in()"),
                Arguments.of("an imported type of another one", base, "package demo; import demo.base.Base.In; %s extends In {}",
                        "demo.base.Base$In.in()"),
                Arguments.of("type arguments", "package demo; abstract class Base<T> { @Test void t() {} }",
                        "package demo; %s extends Base<java.util.List<String>> {}", "demo.Base.t()"),
                Arguments.of("an interface", "package demo; interface Base { @Test default void t() {} }",
                        "package demo; %s implements Base, Other {}", "demo.Base.t()"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7548")
    @ParameterizedTest(name = "{0}")
    @MethodSource("waysToNameASuperclass")
    @DisplayName("a superclass is found by the name that the source gives it, and its tests have the kind of the class that runs them")
    void superclassesAreFound(String way, String base, String subclass, String expected) {
        assertThat(tests("base/Base.java", base, "sub/Sub.java", subclass.formatted("@VeridgerKind(\"INT\") class Sub"))).as(way)
                .contains(expected + " INT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7549")
    @Test
    @DisplayName("of two classes with one name in two modules, a class extends the one of its own module")
    void theSuperclassOfTheSameModule() {
        String sub = "package demo; class %s extends Base {}";
        assertThat(tests("one/src/demo/Base.java", "package demo; @VeridgerKind(\"INT\") abstract class Base { @Test void one() {} }",
                "two/src/demo/Base.java", "package demo; @VeridgerKind(\"E2E\") abstract class Base { @Test void two() {} }",
                "one/src/demo/OneTest.java", sub.formatted("OneTest"), "two/src/demo/TwoTest.java", sub.formatted("TwoTest")))
                .containsExactly("demo.Base.one() INT", "demo.Base.two() E2E");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7550")
    @Test
    @DisplayName("a method that a subclass overrides is not run by it; the subclass runs its own")
    void overriddenMethods() {
        assertThat(tests("A.java", """
                abstract class Base { @Test void kept() {} @Test void replaced() {} @Test void switchedOff() {} }
                @VeridgerKind("INT") class One extends Base { @Test @Override void replaced() {} @Override void switchedOff() {} }
                """)).containsExactly("Base.kept() INT", "One.replaced() INT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7654")
    @Test
    @DisplayName("the nested classes of a superclass are run by its subclasses, with their kind")
    void inheritedNestedClasses() {
        assertThat(tests("A.java", """
                abstract class Base { @Nested class In { @Test void t() {} } }
                @VeridgerKind("INT") class Sub extends Base { }
                """)).containsExactly("Base$In.t() INT");
        assertThat(scan("A.java", """
                abstract class Base { @Nested class In { @Test void t() {} } }
                @VeridgerKind("INT") class One extends Base { }
                @VeridgerKind("UNIT") class Two extends Base { }
                """).problems(true)).singleElement().asString().contains("Base$In.t()", "INT", "UNIT");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7655")
    @Test
    @DisplayName("a nested class that inherits another kind than the one of its outermost class is named")
    void aNestedClassThatInheritsAnotherKind() {
        assertThat(scan("A.java", """
                @VeridgerKind("INT") abstract class Contract { @Test void t() {} }
                @VeridgerKind("UNIT") class A { @Nested class In extends Contract { } }
                """).problems(true)).anySatisfy(problem -> assertThat(problem).contains("A$In", "INT", "UNIT"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7656")
    @Test
    @DisplayName("an abstract class that no file extends counts with the kind that it states, and without one it is named")
    void abstractClassesThatNothingRuns() {
        assertThat(tests("A.java", "@VeridgerKind(\"INT\") abstract class Base { @Test void t() {} }"))
                .containsExactly("Base.t() INT");
        assertThat(scan("A.java", "abstract class Base { @Test void t() {} }").problems(true)).singleElement().asString()
                .contains("Base", "no class that runs them is among the files");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7657")
    @Test
    @DisplayName("a class without a kind whose superclass is not among the files is told so")
    void aSuperclassThatIsNotAmongTheFiles() {
        assertThat(scan("A.java", "class A extends Middle { @Test void t() {} } class Middle extends lib.Base {}").problems(true))
                .singleElement().asString().contains("A: ", "its superclass lib.Base is not among the files");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7658")
    @Test
    @DisplayName("classes that extend each other or themselves in a circle end the search")
    void circles() {
        assertThat(scan("A.java", """
                class A extends B { @Test void a() {} } class B extends A { }
                class C extends C { @Test void c() {} @Nested class In extends C { @Test void in() {} } }
                interface I extends I { @Test default void i() {} }
                """).problems(true)).isNotEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7659")
    @Test
    @DisplayName("every problem of all files is told at once")
    void everyProblemIsTold() {
        List<String> problems = scan("a/A.java", """
                @VeridgerCase("SHOP-TC-UNIT-0009") @VeridgerKind("UNIT") class OnClass { @Test void t() {} }
                @VeridgerKind("unit") class WrongKind { @Test void t() {} }
                @VeridgerKind(Kinds.UNIT) class KindOfAnotherFile { @Test void t() {} }
                @VeridgerKind({"UNIT", "INT"}) class TwoKinds { @Test void t() {} }
                @VeridgerKind("UNIT") class Numbers {
                    @Test @VeridgerCase void none() {}
                    @Test @VeridgerCase({}) void empty() {}
                    @Test @VeridgerCase({"SHOP-TC-UNIT-0001", "SHOP-TC-UNIT-0001"}) void twice() {}
                    @Test @VeridgerCase(Numbers.ELSEWHERE) void notReadable() {}
                    @Test @VeridgerCase(testRef = "shop::pay", kind = "INT") void ofAnEarlierVersion() {}
                }
                """, "b/B.java", "class NoKind { @Test void t() {} }").problems(true);

        for (String named : List.of("OnClass: @VeridgerCase is on a class", "WrongKind: \"unit\"", "KindOfAnotherFile: the kind",
                "TwoKinds: the kind", "Numbers.none(): @VeridgerCase needs at least one", "Numbers.empty(): @VeridgerCase needs",
                "Numbers.twice(): the number SHOP-TC-UNIT-0001", "Numbers.notReadable(): a test case number",
                "Numbers.ofAnEarlierVersion(): @VeridgerCase takes test case numbers alone", "NoKind: the kind")) {
            assertThat(problems).as(named).anySatisfy(problem -> assertThat(problem).startsWith(named));
        }
        assertThat(problems).hasSize(10);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7660")
    @Test
    @DisplayName("one number on two methods of one name in two modules is on two tests")
    void oneNumberOnEqualNames() {
        String source = "package demo; @VeridgerKind(\"UNIT\") class A { @Test @VeridgerCase(\"SHOP-TC-UNIT-0001\") void t() {} }";

        assertThat(scan("one/A.java", source, "two/A.java", source).problems(true)).singleElement().asString()
                .contains("SHOP-TC-UNIT-0001", "demo.A.t()", "one/A.java", "two/A.java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7661")
    @ParameterizedTest
    @ValueSource(strings = {"@DisplayName(\"Adds an item\")", "@org.junit.jupiter.api.DisplayName(NAME)",
            "@DisplayName(\"Adds \" + \"an item\")"})
    @DisplayName("the display name of a test is read where its text can be")
    void displayNames(String annotation) {
        JavaTestFinder finder = new JavaTestFinder(files("A.java", "class A { static final String NAME = \"Adds an item\"; "
                + annotation + " @Test void t() {} @Test void u() {} @Test @DisplayName(Other.NAME) void v() {} }"));

        assertThat(finder.tests()).extracting(JavaTest::displayName).containsExactly("Adds an item", null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7662")
    @Test
    @DisplayName("more tests than the collection holds end the scan")
    void tooManyTests() {
        TestCollection one = new TestCollection(1);
        JavaTestFinder finder = new JavaTestFinder(files("A.java",
                "@VeridgerKind(\"UNIT\") class A { @Test void t() {} @Test void u() {} }"));

        assertThatThrownBy(() -> finder.addTo(one, null)).isInstanceOf(IllegalStateException.class);
    }
}
