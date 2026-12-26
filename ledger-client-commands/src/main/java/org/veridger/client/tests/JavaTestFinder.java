// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.ManifestFormat;
import org.veridger.adapter.junit5.TestCollection;
import org.veridger.adapter.junit5.TestEntry;
import org.veridger.client.tests.JavaSourceFile.Annotation;
import org.veridger.client.tests.JavaSourceFile.Method;
import org.veridger.client.tests.JavaSourceFile.Type;
import org.veridger.client.tests.JavaSourceFile.Value;

/**
 * The tests of a set of Java sources (JUnit 5 and 4, TestNG), as a run of all of them would find them: which methods are tests,
 * which classes run each of them, and what their annotations say. A superclass is looked up among the files given, so a class
 * whose superclass is not one of them has nothing from it.
 *
 * <p>A test is a method where it is declared. Its kind is the one of the outermost class that runs it, which states it or
 * inherits it from a superclass. A method that no class can run (a private one, or one of an inner class that is not
 * {@code @Nested}) is no test. When no class that runs an abstract class or an interface is among the files, the kind that it
 * states itself counts.
 */
final class JavaTestFinder {

    /** The name of the framework of a JUnit test, the same as the one that the JUnit adapter writes. */
    static final String JUNIT = "junit5";
    static final String TESTNG = "testng";

    static final String KIND_ANNOTATION = "VeridgerKind";
    static final String CASE_ANNOTATION = "VeridgerCase";

    private static final String VALUE = "value";
    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate", "RetryingTest");
    private static final Set<String> DISABLED_ANNOTATIONS = Set.of("Disabled", "Ignore");
    private static final Set<String> NOT_RUN = Set.of("private", "static");

    /** The package of the annotations of TestNG: a test annotation of it, imported or qualified, makes a TestNG test. */
    private static final String TESTNG_ANNOTATIONS = "org.testng.annotations.";
    private static final Set<String> TESTNG_IMPORTS = Set.of(TESTNG_ANNOTATIONS + "Test", TESTNG_ANNOTATIONS + "*");

    /**
     * One way in which a type is run: the outermost class of the run, and whether a class of it is switched off. In a run that is
     * not {@code known}, no class that runs the type is among the files, and {@code top} is the type that would be extended.
     */
    record Run(Type top, boolean disabled, boolean known) {
    }

    /** A test method, the type that declares it, and the types that run it, the inherited ones included. */
    record JavaTest(Type type, Method method, List<Type> runners) {

        String name() {
            return type.binaryName() + "." + method.signature();
        }

        String framework() {
            for (Annotation annotation : method.annotations()) {
                if (TEST_ANNOTATIONS.contains(annotation.simpleName())) {
                    boolean testNg = annotation.name().contains(".") ? annotation.name().startsWith(TESTNG_ANNOTATIONS)
                            : "Test".equals(annotation.name()) && importsTestNg(type.file());
                    return testNg ? TESTNG : JUNIT;
                }
            }
            return JUNIT;
        }

        /** The text of {@code @DisplayName}, or null. */
        @Nullable String displayName() {
            Annotation annotation = method.annotation("DisplayName");
            List<Value> values = annotation == null ? List.of() : annotation.valuesOf(VALUE);
            return values.isEmpty() ? null : values.getFirst().text();
        }

        private boolean isDisabled() {
            Annotation test = method.annotation("Test");
            return JavaTestFinder.isDisabled(method.annotations())
                    || test != null && test.valuesOf("enabled").stream().anyMatch(value -> "false".equals(value.written()));
        }
    }

    private final List<JavaSourceFile> files;
    private final Map<String, List<Type>> typesByName = new HashMap<>();
    private final Map<Type, Type> superclasses = new HashMap<>();
    private final Map<Type, List<Type>> interfaces = new HashMap<>();
    private final Map<Type, List<Type>> subtypes = new HashMap<>();
    private final Map<Type, List<Type>> runners = new HashMap<>();
    private final Map<Type, Set<Run>> runs = new HashMap<>();
    private final List<JavaTest> tests = new ArrayList<>();

    JavaTestFinder(List<JavaSourceFile> files) {
        this.files = List.copyOf(files);
        List<Type> types = files.stream().flatMap(file -> file.types().stream()).toList();
        types.forEach(type -> typesByName.computeIfAbsent(type.canonicalName(), _ -> new ArrayList<>()).add(type));
        types.forEach(this::resolveSupertypes);
        types.forEach(type -> runners.put(type, runnersOf(type)));
        resolveRuns(types);
        for (JavaSourceFile file : this.files) {
            file.types().stream().flatMap(type -> type.methods().stream().filter(JavaTestFinder::isTest)
                            .map(method -> new JavaTest(type, method, runners.get(type).stream()
                                    .filter(runner -> declaring(runner, method.signature()) == type).toList())))
                    .sorted(Comparator.comparingInt(test -> test.method().declaration().start())).forEach(tests::add);
        }
    }

    /** Every test method in the order of the files and of their text, also one that no class runs. */
    List<JavaTest> tests() {
        return List.copyOf(tests);
    }

    /** The runs of a test; none when no class runs it. */
    Set<Run> runsOf(JavaTest test) {
        Set<Run> found = new LinkedHashSet<>();
        test.runners().forEach(runner -> found.addAll(runsBy(runner)));
        return found;
    }

    private static boolean isTest(Method method) {
        return method.hasBody() && method.modifiers().stream().noneMatch(NOT_RUN::contains) && method.annotations().stream()
                .map(Annotation::simpleName).anyMatch(name -> TEST_ANNOTATIONS.contains(name) || CASE_ANNOTATION.equals(name));
    }

    private static boolean importsTestNg(JavaSourceFile file) {
        return file.imports().stream().anyMatch(TESTNG_IMPORTS::contains);
    }

    private static boolean isDisabled(List<Annotation> annotations) {
        return annotations.stream().anyMatch(annotation -> DISABLED_ANNOTATIONS.contains(annotation.simpleName()));
    }

    // --- the types

    private void resolveSupertypes(Type type) {
        String written = type.superclass();
        Type superclass = written == null ? null : resolve(type, written);
        if (superclass != null) {
            superclasses.put(type, superclass);
            subtypes.computeIfAbsent(superclass, _ -> new ArrayList<>()).add(type);
        }
        List<Type> found = type.interfaces().stream().map(name -> resolve(type, name)).filter(Objects::nonNull).toList();
        interfaces.put(type, found);
        found.forEach(superinterface -> subtypes.computeIfAbsent(superinterface, _ -> new ArrayList<>()).add(type));
    }

    /** The type that the header of {@code from} means by {@code written}, or null when it is not among the files. */
    private @Nullable Type resolve(Type from, String written) {
        JavaSourceFile file = from.file();
        int dot = written.indexOf('.');
        String first = dot < 0 ? written : written.substring(0, dot);
        String rest = dot < 0 ? "" : written.substring(dot);
        List<String> candidates = new ArrayList<>();
        for (Type scope = from.outer(); scope != null; scope = scope.outer()) {
            candidates.add(scope.canonicalName() + "." + written);
        }
        file.imports().stream().filter(name -> name.endsWith("." + first)).forEach(name -> candidates.add(name + rest));
        candidates.add(file.packageName().isEmpty() ? written : file.packageName() + "." + written);
        file.imports().stream().filter(name -> name.endsWith(".*"))
                .forEach(name -> candidates.add(name.substring(0, name.length() - 1) + written));
        candidates.add(written);
        for (String candidate : candidates) {
            List<Type> found = typesByName.get(candidate);
            if (found != null) {
                return nearest(found, file);
            }
        }
        return null;
    }

    /** The one of several types with one name (in two modules) whose file has the most folders in common with {@code file}. */
    private static Type nearest(List<Type> types, JavaSourceFile file) {
        Type nearest = types.getFirst();
        for (Type type : types) {
            if (commonFolders(type.file(), file) > commonFolders(nearest.file(), file)) {
                nearest = type;
            }
        }
        return nearest;
    }

    private static int commonFolders(JavaSourceFile one, JavaSourceFile other) {
        Path a = Path.of(one.path());
        Path b = Path.of(other.path());
        int common = 0;
        while (common < Math.min(a.getNameCount(), b.getNameCount())
                && Objects.equals(a.getName(common), b.getName(common))) {
            common++;
        }
        return common;
    }

    /** The concrete classes that are or extend {@code type}; the type itself when there is none. */
    private List<Type> runnersOf(Type type) {
        Set<Type> seen = new LinkedHashSet<>(List.of(type));
        Deque<Type> left = new ArrayDeque<>(seen);
        while (!left.isEmpty()) {
            subtypes.getOrDefault(left.remove(), List.of()).stream().filter(seen::add).forEach(left::add);
        }
        List<Type> concrete = seen.stream().filter(Type::isConcrete).toList();
        return concrete.isEmpty() ? List.of(type) : concrete;
    }

    /**
     * Finds the runs of every type. The runs of an inner class are the ones of the class around it, whose subclasses run it too,
     * and those may be inner classes themselves; so they are looked for again until nothing is new.
     */
    private void resolveRuns(List<Type> types) {
        types.forEach(type -> runs.put(type, new LinkedHashSet<>()));
        boolean found = true;
        while (found) {
            found = false;
            for (Type type : types) {
                for (Type runner : runners.get(type)) {
                    found |= runs.get(type).addAll(runsBy(runner));
                }
            }
        }
    }

    /** The runs in which {@code type} itself is run, as far as the runs of the class around it are known. */
    private Set<Run> runsBy(Type type) {
        if (type.isConcrete() && type.isPrivate()) {
            return Set.of();
        }
        Type outer = type.outer();
        if (outer == null || !type.isInner()) {
            boolean disabled = false;
            for (Type around = type; around != null; around = around.outer()) {
                disabled |= isDisabled(around.annotations());
            }
            return Set.of(new Run(type.top(), disabled, type.isConcrete()));
        }
        if (type.annotation("Nested") == null && !importsTestNg(type.file())) {
            return Set.of();
        }
        Set<Run> nested = new LinkedHashSet<>();
        for (Run run : List.copyOf(runs.get(outer))) {
            nested.add(new Run(run.top, run.disabled || isDisabled(type.annotations()), run.known && type.isConcrete()));
        }
        return nested;
    }

    /** The type whose method an object of {@code type} runs for {@code signature}: a class goes before an interface. */
    private @Nullable Type declaring(Type type, String signature) {
        Set<Type> seen = new LinkedHashSet<>();
        for (Type current = type; current != null && seen.add(current); current = superclasses.get(current)) {
            if (current.declares(signature)) {
                return current;
            }
        }
        Deque<Type> left = new ArrayDeque<>(seen);
        while (!left.isEmpty()) {
            for (Type superinterface : interfaces.get(left.remove())) {
                if (superinterface.declares(signature)) {
                    return superinterface;
                }
                if (seen.add(superinterface)) {
                    left.add(superinterface);
                }
            }
        }
        return null;
    }

    // --- what the annotations say

    /** The {@code @VeridgerKind} of {@code type}, its own or the one of its nearest superclass; null when there is none. */
    @Nullable Annotation kindAnnotation(Type type) {
        Set<Type> seen = new HashSet<>();
        for (Type current = type; current != null && seen.add(current); current = superclasses.get(current)) {
            Annotation kind = current.annotation(KIND_ANNOTATION);
            if (kind != null) {
                return kind;
            }
        }
        return null;
    }

    /**
     * Adds every test that a class runs to {@code collection}, with every problem of what the sources declare.
     *
     * @param framework the framework of all tests, or null to tell it from their annotations
     * @throws IllegalStateException when the collection holds the most tests already
     */
    void addTo(TestCollection collection, @Nullable String framework) {
        for (JavaSourceFile file : files) {
            for (Type type : file.types()) {
                if (type.annotation(CASE_ANNOTATION) != null) {
                    collection.addProblem(type.binaryName() + ": @VeridgerCase is on a class, and a test case number belongs on a "
                            + "test method");
                }
            }
        }
        Map<String, String> pathOfNumbered = new HashMap<>();
        for (JavaTest test : tests) {
            Set<Run> found = runsOf(test);
            if (found.isEmpty()) {
                continue;
            }
            List<String> caseIds = caseIds(test, collection);
            String path = test.type().file().path();
            String other = caseIds.isEmpty() ? null : pathOfNumbered.putIfAbsent(test.name(), path);
            if (other != null) {
                collection.addProblem("the number " + String.join(", ", caseIds) + " is on two tests, and a test case belongs to one: "
                        + test.name() + " in " + other + " and in " + path);
            }
            checkNestedKinds(test, collection);
            for (Run run : found) {
                collection.add(new TestEntry(test.name(), kindOf(run, collection), caseIds,
                        framework == null ? test.framework() : framework, path, test.isDisabled() || run.disabled));
            }
        }
    }

    private static List<String> caseIds(JavaTest test, TestCollection collection) {
        Annotation declared = test.method().annotation(CASE_ANNOTATION);
        if (declared == null) {
            return List.of();
        }
        if (!Set.of(VALUE).containsAll(declared.values().keySet())) {
            collection.addProblem(test.name() + ": @VeridgerCase takes test case numbers alone; the title, the kind and all else "
                    + "that describes the test case stand in the ledger");
            return List.of();
        }
        List<String> texts = declared.valuesOf(VALUE).stream().map(Value::text).filter(Objects::nonNull).toList();
        if (texts.size() < declared.valuesOf(VALUE).size()) {
            collection.addProblem(test.name() + ": a test case number in @VeridgerCase must be written as a text or as a static "
                    + "final constant of the same file, because the source is read without running it");
            return List.of();
        }
        try {
            return ManifestFormat.checkCaseIds(texts);
        } catch (IllegalArgumentException refused) {
            collection.addProblem(test.name() + ": " + refused.getMessage());
            return List.of();
        }
    }

    /** The kind that the outermost class of a run states, or null when it states none or a wrong one, which is a problem. */
    private @Nullable String kindOf(Run run, TestCollection collection) {
        String name = run.top.binaryName();
        Annotation stated = kindAnnotation(run.top);
        if (stated == null) {
            String unknown = unknownSuperclass(run.top);
            if (!run.known && !run.top.isConcrete()) {
                collection.addKindProblem(name + ": the kind of its tests is missing, and no class that runs them is among the "
                        + "files: name the files of those classes too, or put @VeridgerKind(\"UNIT\") on it, with the code of "
                        + "their kind");
            } else if (unknown != null) {
                collection.addKindProblem(name + ": the kind of its tests is missing, and its superclass " + unknown
                        + " is not among the files: name the file of that class too, or put @VeridgerKind(\"UNIT\") on " + name
                        + ", with the code of their kind");
            } else {
                collection.addMissingKind(name);
            }
            return null;
        }
        String kind = kindText(stated);
        if (kind == null) {
            collection.addKindProblem(name + ": the kind in @VeridgerKind must be one text or one static final constant of the same "
                    + "file, because the source is read without running it");
            return null;
        }
        try {
            return ManifestFormat.checkKind(kind);
        } catch (IllegalArgumentException refused) {
            collection.addKindProblem(name + ": " + refused.getMessage());
            return null;
        }
    }

    private static @Nullable String kindText(Annotation kind) {
        List<Value> values = kind.valuesOf(VALUE);
        return values.size() == 1 ? values.getFirst().text() : null;
    }

    /** The first superclass of {@code type} that is not among the files, as the source names it, or null. */
    private @Nullable String unknownSuperclass(Type type) {
        Set<Type> seen = new HashSet<>();
        Type last = type;
        while (seen.add(last) && superclasses.containsKey(last)) {
            last = superclasses.get(last);
        }
        return superclasses.containsKey(last) ? null : last.superclass();
    }

    /** Names every class inside another one that runs the test and states another kind than the outermost class. */
    private void checkNestedKinds(JavaTest test, TestCollection collection) {
        for (Type runner : test.runners()) {
            for (Run run : runsBy(runner)) {
                Annotation ofTop = kindAnnotation(run.top);
                String kind = ofTop == null ? null : kindText(ofTop);
                if (kind != null) {
                    checkNestedKinds(runner, run.top, kind, collection);
                }
            }
        }
    }

    private void checkNestedKinds(Type runner, Type top, String kind, TestCollection collection) {
        Type nested = runner;
        Type around = nested.outer();
        while (around != null) {
            Annotation own = kindAnnotation(nested);
            String ownKind = own == null ? null : kindText(own);
            if (ownKind != null && !Objects.equals(ownKind, kind)) {
                collection.addChangedKind(nested.binaryName(), ownKind, top.binaryName(), kind);
            }
            nested = around;
            around = nested.outer();
        }
    }
}
