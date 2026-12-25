// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.tests.JavaSourceFile.Annotation;
import org.veridger.client.tests.JavaSourceFile.Method;
import org.veridger.client.tests.JavaSourceFile.Span;
import org.veridger.client.tests.JavaSourceFile.Type;
import org.veridger.client.tests.JavaSourceFile.Value;

/** What the text of a Java source tells about its types, methods and annotations, and where each of them stands. */
@VeridgerKind("UNIT")
class JavaSourceFileTest {

    private static JavaSourceFile parse(String source) {
        return JavaSourceFile.parse(source, "src/test/java/demo/A.java");
    }

    private static List<String> signatures(String source) {
        return parse(source).types().stream()
                .flatMap(type -> type.methods().stream().map(method -> type.binaryName() + "." + method.signature())).toList();
    }

    /** The texts of the values of {@code @A} on the one method of the class {@code C} with {@code members}. */
    private static List<Value> valuesOfA(String annotation, String members) {
        Method method = parse("class C { " + annotation + " void m() {} " + members + " }").types().getFirst().methods().getFirst();
        return Objects.requireNonNull(method.annotation("A")).valuesOf("value");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7536")
    @Test
    @DisplayName("the places of an annotation and of a declaration are those of the text, also after a byte order mark and with CRLF")
    void placesAreThoseOfTheText() {
        String source = """
                \uFEFFpackage demo;

                /** "doc" */
                @Kind("UNIT")
                public class A {
                    // @Test void no() {}
                    @Test @Case({"a", "b"}) void adds(int n) { }
                    static class B { }
                }
                """.replace("\n", "\r\n");
        JavaSourceFile file = parse(source);

        Type a = file.types().getFirst();
        assertThat(source.substring(a.start())).startsWith("@Kind(\"UNIT\")\r\npublic class A");
        assertThat(text(source, a.annotations().getFirst().span())).isEqualTo("@Kind(\"UNIT\")");
        Method adds = a.methods().getFirst();
        assertThat(text(source, adds.declaration())).isEqualTo("@Test @Case({\"a\", \"b\"}) void adds(int n) { }");
        assertThat(adds.annotations().stream().map(Annotation::span).map(span -> text(source, span)))
                .containsExactly("@Test", "@Case({\"a\", \"b\"})");
        assertThat(source.substring(file.types().get(1).start())).startsWith("static class B");
    }

    private static String text(String source, Span span) {
        return source.substring(span.start(), span.end());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7537")
    @Test
    @DisplayName("types nest in classes, interfaces, enums, records and annotation types, and members of every form are told apart")
    void typesAndMembers() {
        String source = """
                package demo;
                import java.util.*;
                import static java.util.List.of;
                abstract class A<T extends Comparable<T>> extends demo.base.Base<T> implements One, two.Two<T[]> {
                    { int block = 1; }
                    static { new Object() { void hidden() {} }; }
                    int[] array = {1, 2}, other = new int[] {3};
                    Runnable run = () -> { class Local { void local() {} } };
                    A() { this(1); }
                    A(int size) { }
                    abstract void open();
                    <U> Map<String, List<U>> generic(U one) throws java.io.IOException, IllegalStateException { return null; }
                    int old()[] { return array; }
                    enum Color { RED { void inConstant() {} }, GREEN(1); Color(int... n) {} void ofEnum() {} }
                    enum Empty { }
                    record Pair(int a, String b) { Pair { } void ofRecord() {} }
                    interface Shape { int SIDES = 4; void area(); default void drawn() {} class Inside { void inside() {} } }
                    @interface Mark { String value() default "x"; int[] sizes() default {}; }
                    static final class Fixed { }
                    non-sealed class Free { void free() {} }
                    void last() { }
                }
                """;

        JavaSourceFile file = parse(source);

        assertThat(file.packageName()).isEqualTo("demo");
        assertThat(file.imports()).containsExactly("java.util.*");
        assertThat(file.types()).extracting(Type::binaryName).containsExactly("demo.A", "demo.A$Color", "demo.A$Empty",
                "demo.A$Pair", "demo.A$Shape", "demo.A$Shape$Inside", "demo.A$Mark", "demo.A$Fixed", "demo.A$Free");
        assertThat(file.types().getFirst().superclass()).isEqualTo("demo.base.Base");
        assertThat(file.types().getFirst().interfaces()).containsExactly("One", "two.Two");
        assertThat(signatures(source)).containsExactly("demo.A.open()", "demo.A.generic(Object)", "demo.A.old()", "demo.A.last()",
                "demo.A$Color.ofEnum()", "demo.A$Pair.ofRecord()", "demo.A$Shape.area()", "demo.A$Shape.drawn()",
                "demo.A$Shape$Inside.inside()", "demo.A$Mark.value()", "demo.A$Mark.sizes()", "demo.A$Free.free()");
        assertThat(file.types()).filteredOn(Type::isConcrete).extracting(Type::simpleName)
                .containsExactly("Pair", "Inside", "Fixed", "Free");
        assertThat(file.types()).filteredOn(Type::isInner).extracting(Type::simpleName).containsExactly("Free");
        assertThat(file.types().getFirst().methods()).filteredOn(method -> !method.hasBody()).extracting(Method::signature)
                .containsExactly("open()");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7538")
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            java.util.List<String> items, int[] counts, String... rest | List, int[], String[]
            final String args[], int[] a[]                             | String[], int[][]
            java.util.Map.Entry<String, int[]> entry                   | Entry
            @Ann(x = {1, 2}) @Other String a, final @Ann("b,c") long b | String, long
            T item, T[] items, U other, V any                          | Comparable, Comparable[], Number, Object
            demo.T item                                                | T
            C this, int a                                              | int
            """)
    @DisplayName("a parameter has the simple name that its type has once it is compiled")
    void parameterTypes(String parameters, String expected) {
        assertThat(signatures("class C<T extends Comparable<T>> { class In { <U extends Number & Runnable, V> void m(" + parameters
                + ") {} } }")).containsExactly("C$In.m(" + expected + ")");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7539")
    @Test
    @DisplayName("a value is a literal, a constant of the file, or both joined; what only a compiler can tell has no text")
    void valuesOfAnnotations() {
        String constants = "static final String LATER = FIRST + \"b\"; private static final String FIRST = \"a\"; "
                + "String changes = \"x\"; static final int SIZE = 1; "
                + "static class P { static final String TWICE = \"1\"; } static class Q { static final String TWICE = \"2\"; }";

        assertThat(valuesOfA("@A({FIRST, C.LATER, \"c\" + LATER + \"d\"})", constants)).extracting(Value::text)
                .containsExactly("a", "ab", "cabd");
        assertThat(valuesOfA("@A({ELSEWHERE, Other.FIRST, changes, TWICE, SIZE, 1, \"a\" + 1, \"a\" +, name(), @B(\"b\"), 'c'})",
                constants)).hasSize(11).extracting(Value::text).containsOnlyNulls();
        assertThat(valuesOfA("@A(value = Other . NAME)", constants)).extracting(Value::written).containsExactly("Other . NAME");
        assertThat(valuesOfA("@A({})", constants)).isEmpty();
        assertThat(valuesOfA("@A", constants)).isEmpty();
        assertThat(valuesOfA("@A()", constants)).isEmpty();
        assertThat(valuesOfA("@demo.marks.A(other = \"x\", value = \"y\",)", constants)).extracting(Value::text)
                .containsExactly("y");
    }

    static Stream<List<String>> literals() {
        return Stream.of(List.of("\"a\\\"b\\\\\"", "a\"b\\"), List.of("\"\\u0041\\uuu0042\"", "AB"),
                List.of("\"\\\\u0041\"", "\\u0041"), List.of("\"\\t\\101\\s\"", "\tA "),
                List.of("\"\"\"\n        one\n          \"two\" \\\n        three\"\"\"", "one\n  \"two\" three"),
                List.of("\"// no /* comment */\"", "// no /* comment */"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7540")
    @ParameterizedTest
    @MethodSource("literals")
    @DisplayName("the text of a literal is its value: escapes, Unicode escapes and the indentation of a text block are resolved")
    void textOfLiterals(List<String> literal) {
        assertThat(valuesOfA("@A(" + literal.getFirst() + ")", "")).extracting(Value::text).containsExactly(literal.get(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7541")
    @Test
    @DisplayName("a literal with an escape that Java does not have has no text")
    void wrongEscapesHaveNoText() {
        assertThat(valuesOfA("@A(\"\\q\")", "")).extracting(Value::text).containsOnlyNulls();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7542")
    @ParameterizedTest
    @ValueSource(strings = {"", "class", "class C", "class C extends", "class C<T {", "class Bad(int a; { }", "}}}", ")]}(",
            "class C { @", "class C { @Test(", "class C { @Test({\"a\") void m() {} }", "class C { void m(", "class C { void m() throws",
            "class C { void m(int) {} }", "class C { String s = \"eof", "class C { char c = 'e", "class C { String s = \"\"\"",
            "class C { /* open", "class C { int a = b < c; } class D<", "enum E { A, B", "import", "package", "@interface", "record R(",
            "class C { <T", "class C { @A(x = ) void m() {} }", "class C { \"\\"})
    @DisplayName("a source that does not compile is read as far as it goes, without a failure and without an end")
    void brokenSourcesAreRead(String source) {
        assertThatCode(() -> Assertions.assertTimeoutPreemptively(Duration.ofSeconds(20), () -> parse(source)))
                .doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7543")
    @Test
    @DisplayName("types and brackets nest as deep as a file can hold them")
    void deepNesting() {
        int depth = 50_000;

        assertThat(parse("class A{".repeat(depth) + "}".repeat(depth)).types()).hasSize(depth);
        assertThat(signatures("class C { int x = " + "(".repeat(depth) + "1" + ")".repeat(depth) + "; void m() {} }"))
                .containsExactly("C.m()");
    }
}
