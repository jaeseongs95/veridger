// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.platform.commons.PreconditionViolationException;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.FileSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Reads the tests of a JUnit Platform {@link TestPlan}: the name, the kind, the numbers, the source path and whether the source
 * switches a test off. It needs no API of a test engine.
 *
 * <p>A test is a method where it is <em>declared</em>. The rows of a parameterized test, repetitions, dynamic tests and the runs
 * of subclasses that inherit the method are runs of that one test. Its kind is the one of the class that runs it.
 */
final class JUnitTests {

    static final List<String> DEFAULT_SOURCE_ROOTS = List.of(
            "src/test/java",
            "src/test/kotlin",
            "src/test/groovy",
            "src/it/java",
            "src/integrationTest/java");

    private static final List<String> SOURCE_EXTENSIONS = List.of(".java", ".kt", ".groovy");

    private static final Set<String> DISABLED_ANNOTATIONS = Set.of("org.junit.jupiter.api.Disabled", "org.junit.Ignore");

    /** The annotation of a test that is tried again until it passes, by its simple name: several libraries have one. */
    private static final String RETRY_ANNOTATION = "RetryingTest";

    /** The type of the segment of a unique id that names one invocation of a parameterized class. */
    private static final String CLASS_INVOCATION = "class-template-invocation";

    /** The type of the segment of a unique id that names a test engine. */
    private static final String ENGINE = "engine";

    /** What stands between the parts of a name that come from several places. */
    private static final String SEPARATOR = " > ";

    private final Path projectRoot;
    private final List<String> sourceRoots;
    private final String framework;
    private final TestCollection collection;

    JUnitTests(Path projectRoot, List<String> sourceRoots, String framework, TestCollection collection) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.sourceRoots = sourceRoots.isEmpty() ? DEFAULT_SOURCE_ROOTS : List.copyOf(sourceRoots);
        this.framework = framework;
        this.collection = collection;
    }

    /**
     * What stands for the tests at and below {@code root} in {@code plan}: every test, and every method that has no test below
     * it (a parameterized, repeated or dynamic test before its invocations are known, or when they never came).
     */
    static List<TestIdentifier> testsBelow(TestPlan plan, TestIdentifier root) {
        List<TestIdentifier> tests = new ArrayList<>();
        if (standsForATest(plan, root)) {
            tests.add(root);
        }
        for (TestIdentifier descendant : plan.getDescendants(root)) {
            if (standsForATest(plan, descendant)) {
                tests.add(descendant);
            }
        }
        return tests;
    }

    private static boolean standsForATest(TestPlan plan, TestIdentifier identifier) {
        return identifier.isTest() || hasMethodSource(identifier) && declaringNode(identifier, plan).equals(identifier)
                && plan.getDescendants(identifier).stream().noneMatch(TestIdentifier::isTest);
    }

    /** Whether {@code identifier} is a method or an invocation of one. */
    static boolean belongsToMethod(TestIdentifier identifier, TestPlan plan) {
        return hasMethodSource(declaringNode(identifier, plan));
    }

    /**
     * Adds the test that {@code identifier} belongs to in {@code plan} to the collection, with every problem of what it declares,
     * and answers it as the collection keeps it.
     */
    TestEntry add(TestIdentifier identifier, TestPlan plan) {
        TestIdentifier node = declaringNode(identifier, plan);
        String name = ManifestFormat.displayName(nameOf(node, plan));
        return collection.add(new TestEntry(name, kindOf(node, plan, name), caseIdsOf(node, name), framework, pathOf(node, plan),
                isDisabledInSource(identifier, plan)));
    }

    /**
     * The node of the test that {@code identifier} belongs to: the outermost method among it and its ancestors, else the
     * identifier itself. The invocations of a method are no tests of their own, and a dynamic node may name any source with its
     * URI (a file, a class, another method), so the method names the test.
     */
    private static TestIdentifier declaringNode(TestIdentifier identifier, TestPlan plan) {
        TestIdentifier declaring = identifier;
        for (TestIdentifier ancestor : ancestors(identifier, plan)) {
            if (hasMethodSource(ancestor)) {
                declaring = ancestor;
            }
        }
        return declaring;
    }

    private static boolean hasMethodSource(TestIdentifier identifier) {
        return identifier.getSource().orElse(null) instanceof MethodSource;
    }

    /** The ancestors of a node, the nearest one first. */
    private static List<TestIdentifier> ancestors(TestIdentifier identifier, TestPlan plan) {
        List<TestIdentifier> found = new ArrayList<>();
        Optional<TestIdentifier> parent = plan.getParent(identifier);
        while (parent.isPresent()) {
            found.add(parent.get());
            parent = plan.getParent(parent.get());
        }
        return found;
    }

    /** The display names from below the class or the engine that has the node down to the node. */
    private static String displayPath(TestIdentifier node, TestPlan plan) {
        Deque<String> names = new ArrayDeque<>();
        names.addFirst(node.getDisplayName());
        for (TestIdentifier ancestor : ancestors(node, plan)) {
            if (ancestor.getSource().orElse(null) instanceof ClassSource || ENGINE.equals(segmentType(ancestor))) {
                break;
            }
            names.addFirst(ancestor.getDisplayName());
        }
        return String.join(SEPARATOR, names);
    }

    private static String segmentType(TestIdentifier identifier) {
        return identifier.getUniqueIdObject().getLastSegment().getType();
    }

    private String nameOf(TestIdentifier node, TestPlan plan) {
        if (node.getSource().orElse(null) instanceof MethodSource source) {
            Method method = javaMethod(source);
            String owner = method == null ? source.getClassName() : method.getDeclaringClass().getName();
            return owner + "." + source.getMethodName() + "(" + simpleParameterList(source.getMethodParameterTypes()) + ")";
        }
        String place = placeOf(node, plan);
        return place == null ? displayPath(node, plan) : place + SEPARATOR + displayPath(node, plan);
    }

    /** The class or the file that a test without a method stands in, or null. */
    private @Nullable String placeOf(TestIdentifier node, TestPlan plan) {
        List<TestIdentifier> around = new ArrayList<>(List.of(node));
        around.addAll(ancestors(node, plan));
        for (TestIdentifier place : around) {
            TestSource source = place.getSource().orElse(null);
            if (source instanceof ClassSource type) {
                return type.getClassName();
            }
            if (source instanceof FileSource file) {
                return relativize(file.getFile().toPath());
            }
        }
        return null;
    }

    private List<String> caseIdsOf(TestIdentifier node, String name) {
        Method method = node.getSource().orElse(null) instanceof MethodSource source ? javaMethod(source) : null;
        VeridgerCase declared = method == null ? null : method.getAnnotation(VeridgerCase.class);
        if (declared == null) {
            return List.of();
        }
        try {
            return ManifestFormat.checkCaseIds(List.of(declared.value()));
        } catch (IllegalArgumentException refused) {
            collection.addProblem(name + ": " + refused.getMessage());
            return List.of();
        }
    }

    /** The kind of the class that runs the test, or null when it states none or a wrong one, which is a problem. */
    private @Nullable String kindOf(TestIdentifier node, TestPlan plan, String name) {
        List<Class<?>> classes = classesAround(node, plan);
        if (classes.isEmpty()) {
            collection.addKindProblem(name + ": the kind of the test is missing, and it stands in no class that could state one: "
                    + "run it from a class with @VeridgerKind(\"UNIT\"), with the code of its kind");
            return null;
        }
        Class<?> top = classes.getLast();
        VeridgerKind stated = top.getAnnotation(VeridgerKind.class);
        if (stated == null) {
            collection.addMissingKind(top.getName());
            return null;
        }
        String kind;
        try {
            kind = ManifestFormat.checkKind(stated.value());
        } catch (IllegalArgumentException refused) {
            collection.addKindProblem(top.getName() + ": " + refused.getMessage());
            return null;
        }
        for (Class<?> nested : classes.subList(0, classes.size() - 1)) {
            VeridgerKind own = nested.getAnnotation(VeridgerKind.class);
            if (own != null && !own.value().equals(kind)) {
                collection.addChangedKind(nested.getName(), own.value(), top.getName(), kind);
            }
        }
        return kind;
    }

    /**
     * The classes that a test runs in, from the class that has it to the top-level class. The classes come from the plan where
     * it tells them, as a class may run the nested classes that its superclass declares.
     */
    private static List<Class<?>> classesAround(TestIdentifier node, TestPlan plan) {
        List<TestIdentifier> nodes = new ArrayList<>(List.of(node));
        nodes.addAll(ancestors(node, plan));
        List<Class<?>> planned = new ArrayList<>();
        for (TestIdentifier around : nodes) {
            Class<?> type = around.getSource().map(JUnitTests::classOf).orElse(null);
            if (type != null && !planned.contains(type)) {
                planned.add(type);
            }
        }
        List<Class<?>> classes = new ArrayList<>();
        Class<?> current = planned.isEmpty() ? null : planned.getFirst();
        int next = 1;
        while (current != null) {
            classes.add(current);
            Class<?> enclosing = current.getEnclosingClass();
            current = enclosing;
            if (enclosing != null && next < planned.size() && enclosing.isAssignableFrom(planned.get(next))) {
                current = planned.get(next++);
            }
        }
        return classes;
    }

    private static @Nullable Class<?> classOf(TestSource source) {
        return switch (source) {
            case MethodSource method -> javaClass(method);
            case ClassSource type -> javaClass(type);
            default -> null;
        };
    }

    /**
     * Whether the source switches off the method that {@code identifier} belongs to, its class or a class around it with
     * {@code @Disabled} or {@code @Ignore}.
     */
    boolean isDisabledInSource(TestIdentifier identifier, TestPlan plan) {
        TestIdentifier node = declaringNode(identifier, plan);
        Method method = node.getSource().orElse(null) instanceof MethodSource source ? javaMethod(source) : null;
        return method != null && isDisabled(method.getAnnotations())
                || classesAround(node, plan).stream().anyMatch(type -> isDisabled(type.getAnnotations()))
                || ancestors(node, plan).stream().flatMap(ancestor -> ancestor.getSource().stream()).map(JUnitTests::classOf)
                        .anyMatch(type -> type != null && isDisabled(type.getAnnotations()));
    }

    private static boolean isDisabled(Annotation[] annotations) {
        return Arrays.stream(annotations).anyMatch(annotation ->
                DISABLED_ANNOTATIONS.contains(annotation.annotationType().getName()));
    }

    /**
     * What tells the runs of a test apart: the unique id of the node, so that the same node in a later plan is a retry of this
     * run, and two rows never are. The invocations of a retry template ({@code @RetryingTest}) are retries of one run.
     */
    static String runOf(TestIdentifier identifier, TestPlan plan) {
        return isRetryTemplate(declaringNode(identifier, plan)) ? declaringNode(identifier, plan).getUniqueId()
                : identifier.getUniqueId();
    }

    private static boolean isRetryTemplate(TestIdentifier node) {
        Method method = node.getSource().orElse(null) instanceof MethodSource source ? javaMethod(source) : null;
        return method != null && Arrays.stream(method.getAnnotations())
                .anyMatch(annotation -> RETRY_ANNOTATION.equals(annotation.annotationType().getSimpleName()));
    }

    /**
     * The name of the part of the test that a run gives: the class that runs it when the method is inherited, the invocation of
     * a parameterized class, and the display names of the invocation of the method, or the display name of the method itself.
     */
    static String partOf(TestIdentifier identifier, TestPlan plan) {
        TestIdentifier node = declaringNode(identifier, plan);
        Deque<String> names = new ArrayDeque<>();
        if (!identifier.equals(node) && !isRetryTemplate(node)) {
            names.addFirst(identifier.getDisplayName());
            for (TestIdentifier ancestor : ancestors(identifier, plan)) {
                if (ancestor.equals(node)) {
                    break;
                }
                names.addFirst(ancestor.getDisplayName());
            }
        } else {
            names.addFirst(node.getDisplayName());
        }
        for (TestIdentifier ancestor : ancestors(node, plan)) {
            if (CLASS_INVOCATION.equals(segmentType(ancestor))) {
                names.addFirst(ancestor.getDisplayName());
            }
        }
        if (node.getSource().orElse(null) instanceof MethodSource source) {
            Method method = javaMethod(source);
            Class<?> inheriting = method == null ? null : inheritingClass(method, classesAround(node, plan));
            if (inheriting != null) {
                names.addFirst(inheriting.getName());
            }
        }
        return String.join(SEPARATOR, names);
    }

    /** The class that runs the method, or one around it, when it is not the one where the source declares it; else null. */
    private static @Nullable Class<?> inheritingClass(Method method, List<Class<?>> classes) {
        Class<?> declared = method.getDeclaringClass();
        for (Class<?> running : classes) {
            if (declared != running) {
                return running;
            }
            declared = declared.getEnclosingClass();
        }
        return null;
    }

    private @Nullable String pathOf(TestIdentifier node, TestPlan plan) {
        if (node.getSource().orElse(null) instanceof MethodSource source) {
            Method method = javaMethod(source);
            return sourceOfClass(method == null ? source.getClassName() : method.getDeclaringClass().getName());
        }
        List<TestIdentifier> around = new ArrayList<>(List.of(node));
        around.addAll(ancestors(node, plan));
        for (TestIdentifier place : around) {
            TestSource source = place.getSource().orElse(null);
            if (source instanceof FileSource file) {
                return relativize(file.getFile().toPath());
            }
            if (source instanceof ClassSource type) {
                return sourceOfClass(type.getClassName());
            }
        }
        return null;
    }

    /** The source file of a class below the project root, or where it would stand in its package when there is none. */
    private String sourceOfClass(String className) {
        int nested = className.indexOf('$');
        String basePath = (nested >= 0 ? className.substring(0, nested) : className).replace('.', '/');
        for (String sourceRoot : sourceRoots) {
            for (String extension : SOURCE_EXTENSIONS) {
                Path candidate = projectRoot.resolve(sourceRoot).resolve(basePath + extension).normalize();
                if (candidate.startsWith(projectRoot) && Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    return relativize(candidate);
                }
            }
        }
        return basePath + ".java";
    }

    private String relativize(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        return (normalized.startsWith(projectRoot) ? projectRoot.relativize(normalized) : normalized.getFileName()).toString();
    }

    /**
     * The method of {@code source}, or null when its class or method cannot be found. A {@link LinkageError} (a class that is
     * found but cannot be linked) is not a missing method: it propagates.
     */
    private static @Nullable Method javaMethod(MethodSource source) {
        try {
            return source.getJavaMethod();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    private static @Nullable Class<?> javaClass(MethodSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    private static @Nullable Class<?> javaClass(ClassSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    /** The simple names of the parameter types that JUnit gives as a list of class names. */
    static String simpleParameterList(@Nullable String parameterTypes) {
        if (parameterTypes == null || parameterTypes.isBlank()) {
            return "";
        }
        return Arrays.stream(parameterTypes.split(",")).map(type -> simpleParameterType(type.strip()))
                .collect(Collectors.joining(", "));
    }

    private static String simpleParameterType(String token) {
        int dimensions = 0;
        while (dimensions < token.length() && token.charAt(dimensions) == '[') {
            dimensions++;
        }
        String base = token.substring(dimensions);
        if (dimensions > 0) {
            base = base.startsWith("L") && base.endsWith(";") ? base.substring(1, base.length() - 1) : primitive(base);
        }
        while (base.endsWith("[]")) {
            dimensions++;
            base = base.substring(0, base.length() - 2);
        }
        int separator = Math.max(base.lastIndexOf('.'), base.lastIndexOf('$'));
        return base.substring(separator + 1) + "[]".repeat(dimensions);
    }

    /** The name of the element type of a primitive array as the name of its class has it. */
    private static String primitive(String descriptor) {
        return switch (descriptor) {
            case "Z" -> "boolean";
            case "B" -> "byte";
            case "C" -> "char";
            case "D" -> "double";
            case "F" -> "float";
            case "I" -> "int";
            case "J" -> "long";
            case "S" -> "short";
            default -> descriptor;
        };
    }

    /** The source folders of a comma-separated list; the usual ones when it is blank. */
    static List<String> parseSourceRoots(@Nullable String raw) {
        if (raw == null) {
            return DEFAULT_SOURCE_ROOTS;
        }
        List<String> parsed = Arrays.stream(raw.split(",")).map(String::strip).filter(root -> !root.isEmpty()).toList();
        return parsed.isEmpty() ? DEFAULT_SOURCE_ROOTS : parsed;
    }
}
