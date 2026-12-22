// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.platform.commons.PreconditionViolationException;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.TestTag;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.FileSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Derives stable Veridger test references, QA metadata (case kind, title, purpose, preconditions, steps,
 * expected result, priority), source paths, tags, and source-disabled markers from JUnit Platform
 * {@link TestIdentifier} metadata without depending on engine-specific APIs at compile time.
 */
final class JUnitKeyBuilder {

    private static final List<String> DEFAULT_SOURCE_ROOTS = List.of(
            "src/test/java",
            "src/test/kotlin",
            "src/test/groovy",
            "src/it/java",
            "src/integrationTest/java");

    private static final List<String> SOURCE_EXTENSIONS = List.of(".java", ".kt", ".groovy");

    private static final List<String> DISABLED_ANNOTATIONS = List.of(
            "org.junit.jupiter.api.Disabled",
            "org.junit.Ignore");

    private final @Nullable Path projectRoot;
    private final List<String> sourceRoots;
    private final TestKindMap kinds;

    JUnitKeyBuilder(@Nullable Path projectRoot, @Nullable List<String> sourceRoots, TestKindMap kinds) {
        this.kinds = kinds;
        this.projectRoot = projectRoot == null ? null : projectRoot.toAbsolutePath().normalize();
        this.sourceRoots = sourceRoots == null || sourceRoots.isEmpty()
                ? DEFAULT_SOURCE_ROOTS
                : List.copyOf(sourceRoots);
    }

    /** Builds a normalized v2 {@link ManifestFormat.CaseEntry} from the declaring test of {@code identifier} in {@code plan}. */
    ManifestFormat.CaseEntry buildCaseEntry(TestIdentifier identifier, @Nullable TestPlan plan, String framework,
            boolean disabled) {
        TestIdentifier declaring = declaringTest(identifier, plan);
        String testRef = keyOf(declaring);
        VeridgerCase methodAnn = methodAnnotation(declaring);
        String path = pathOf(declaring);
        String caseKind = ManifestFormat.normalizeCaseKind(kinds.resolve(declaredKind(declaring, methodAnn), path));
        String title = resolveTitle(declaring, methodAnn);
        String purpose = nonBlankOr(methodAnn == null ? null : methodAnn.purpose(), title);
        String preconditions = nonBlankOrNull(methodAnn == null ? null : methodAnn.preconditions());
        String steps = nonBlankOrNull(methodAnn == null ? null : methodAnn.steps());
        String expectedResult = nonBlankOrNull(methodAnn == null ? null : methodAnn.expectedResult());
        String priority = resolvePriority(declaring, methodAnn);
        List<String> tags = tagsOf(declaring, plan);
        return new ManifestFormat.CaseEntry(
                caseKind,
                testRef,
                title,
                purpose,
                preconditions,
                steps,
                expectedResult,
                priority,
                framework,
                path,
                tags.isEmpty() ? null : tags,
                disabled);
    }

    /**
     * The test that {@code identifier} belongs to: the outermost method among it and its ancestors in {@code plan}, else
     * {@code identifier} itself. The invocations of a method are not tests of their own, and a dynamic node may name any
     * source with its URI (a file, a class, another method) or a source that no reference can be made of; the discovery
     * and the static scanner only ever see the method, so the method names the case.
     */
    private static TestIdentifier declaringTest(TestIdentifier identifier, @Nullable TestPlan plan) {
        TestIdentifier declaring = identifier;
        if (plan != null) {
            Optional<TestIdentifier> ancestor = plan.getParent(identifier);
            while (ancestor.isPresent()) {
                if (hasMethodSource(ancestor.get())) {
                    declaring = ancestor.get();
                }
                ancestor = plan.getParent(ancestor.get());
            }
        }
        return declaring;
    }

    private static boolean hasMethodSource(TestIdentifier identifier) {
        return identifier.getSource().orElse(null) instanceof MethodSource;
    }

    /** Whether {@code identifier} is a method or an invocation of one. */
    static boolean belongsToMethod(TestIdentifier identifier, TestPlan plan) {
        return hasMethodSource(declaringTest(identifier, plan));
    }

    /**
     * What stands for the cases at and below {@code root} in {@code plan}: every test, and every method that has no test
     * below it (a parameterized, repeated or dynamic test before its invocations are known, or when they never came).
     */
    static List<TestIdentifier> caseIdentifiers(TestPlan plan, TestIdentifier root) {
        List<TestIdentifier> cases = new ArrayList<>();
        if (isCase(plan, root)) {
            cases.add(root);
        }
        for (TestIdentifier descendant : plan.getDescendants(root)) {
            if (isCase(plan, descendant)) {
                cases.add(descendant);
            }
        }
        return cases;
    }

    private static boolean isCase(TestPlan plan, TestIdentifier identifier) {
        return identifier.isTest() || hasMethodSource(identifier) && declaringTest(identifier, plan).equals(identifier)
                && plan.getDescendants(identifier).stream().noneMatch(TestIdentifier::isTest);
    }

    /** The {@code test_ref} of the test that {@code identifier} belongs to in {@code plan}. */
    String keyOf(TestIdentifier identifier, TestPlan plan) {
        return keyOf(declaringTest(identifier, plan));
    }

    /** Builds a deterministic Veridger test reference matching Gradle/Surefire JUnit naming conventions. */
    String keyOf(TestIdentifier identifier) {
        return identifier.getSource().map(source -> switch (source) {
            case MethodSource method -> methodKey(method);
            case ClassSource type -> classKey(type);
            case FileSource file -> fileKey(file);
            default -> ManifestFormat.normalizeTestRef(identifier.getUniqueId());
        }).orElseGet(() -> ManifestFormat.normalizeTestRef(identifier.getUniqueId()));
    }

    private String methodKey(MethodSource ms) {
        String customRef = customMethodTestRef(ms);
        String base = customRef != null
                ? customRef
                : ms.getClassName() + "." + ms.getMethodName()
                        + "(" + simpleParameterList(ms.getMethodParameterTypes()) + ")";
        return ManifestFormat.normalizeTestRef(base);
    }

    /**
     * Returns the bucket that folds the attempts of one test under its {@code test_ref}: the unique id of the test, so
     * that a retry of the same test (same id, in a later test plan) folds into {@code flaky=true} while two tests that
     * share a {@code test_ref} (the invocations of a parameterized, repeated or dynamic test, methods that declare the
     * same {@code @VeridgerCase(testRef)}, the tests of one class or one file) each keep their own bucket, so one that
     * fails is never folded with another that passes into a flaky PASS. The invocations of a retry template
     * ({@code @RetryingTest}) are retries of one test and share its bucket, the unique id of the template in {@code plan}.
     */
    String invocationBucket(TestIdentifier identifier, @Nullable TestPlan plan) {
        TestIdentifier declaring = declaringTest(identifier, plan);
        boolean retries = declaring.getSource().orElse(null) instanceof MethodSource method && isRetryTemplateMethod(method);
        return retries ? declaring.getUniqueId() : identifier.getUniqueId();
    }

    private static @Nullable String customMethodTestRef(MethodSource ms) {
        Method method = resolveJavaMethod(ms);
        if (method == null) {
            return null;
        }
        VeridgerCase annotation = method.getAnnotation(VeridgerCase.class);
        if (annotation == null || annotation.testRef().isBlank()) {
            return null;
        }
        return ManifestFormat.normalizeTestRef(annotation.testRef());
    }

    /** A test whose source is a class is the class: its display name is the title and its invocations fold into it. */
    private static String classKey(ClassSource cs) {
        return ManifestFormat.normalizeTestRef(cs.getClassName());
    }

    /** A test whose source is a file is the file: its display name is the title and its invocations fold into it. */
    private String fileKey(FileSource fs) {
        return ManifestFormat.normalizeTestRef(relativize(fs.getFile().toPath()));
    }

    /** Extracts a human-readable QA title ({@link VeridgerCase#title()} when declared, else JUnit display name). */
    String titleOf(TestIdentifier identifier) {
        return resolveTitle(identifier, methodAnnotation(identifier));
    }

    private static String resolveTitle(TestIdentifier identifier, @Nullable VeridgerCase methodAnn) {
        if (methodAnn != null && !methodAnn.title().isBlank()) {
            return methodAnn.title().strip();
        }
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource ms && !invocationSuffix(identifier).isEmpty()) {
            String methodDisplayName = methodDisplayNameAnnotation(ms);
            if (methodDisplayName != null && !methodDisplayName.isBlank()) {
                return methodDisplayName.strip();
            }
            return ms.getMethodName() + "(" + simpleParameterList(ms.getMethodParameterTypes()) + ")";
        }
        return identifier.getDisplayName();
    }

    private static @Nullable String methodDisplayNameAnnotation(MethodSource ms) {
        Method method = resolveJavaMethod(ms);
        if (method == null) {
            return null;
        }
        Class<?> displayNameType;
        try {
            displayNameType = Class.forName("org.junit.jupiter.api.DisplayName", false,
                    method.getDeclaringClass().getClassLoader());
        } catch (ClassNotFoundException ignored) {
            return null;
        }
        for (java.lang.annotation.Annotation ann : method.getAnnotations()) {
            if (displayNameType.isInstance(ann)) {
                try {
                    Object val = displayNameType.getMethod("value").invoke(ann);
                    return val instanceof String ? (String) val : null;
                } catch (ReflectiveOperationException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    /** The kind declared on the method or on an enclosing class ({@code @VeridgerCase(kind)}), or null. */
    private static @Nullable String declaredKind(TestIdentifier identifier, @Nullable VeridgerCase methodAnn) {
        if (methodAnn != null && !methodAnn.kind().isBlank()) {
            return methodAnn.kind();
        }
        return inheritedClassKind(identifier.getSource().orElse(null));
    }

    private static @Nullable String resolvePriority(TestIdentifier identifier, @Nullable VeridgerCase methodAnn) {
        if (methodAnn != null && !methodAnn.priority().isBlank()) {
            return ManifestFormat.normalizePriority(methodAnn.priority());
        }
        String inherited = inheritedClassPriority(identifier.getSource().orElse(null));
        return ManifestFormat.normalizePriority(inherited);
    }

    private static @Nullable VeridgerCase methodAnnotation(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource) {
            Method method = resolveJavaMethod((MethodSource) maybeSource.get());
            if (method != null) {
                return method.getAnnotation(VeridgerCase.class);
            }
        }
        return null;
    }

    private static @Nullable String inheritedClassKind(@Nullable TestSource source) {
        Class<?> current = resolveSourceClass(source);
        while (current != null) {
            VeridgerCase ann = current.getAnnotation(VeridgerCase.class);
            if (ann != null && !ann.kind().isBlank()) {
                return ann.kind().strip();
            }
            current = current.getEnclosingClass();
        }
        return null;
    }

    private static @Nullable String inheritedClassPriority(@Nullable TestSource source) {
        Class<?> current = resolveSourceClass(source);
        while (current != null) {
            VeridgerCase ann = current.getAnnotation(VeridgerCase.class);
            if (ann != null && !ann.priority().isBlank()) {
                return ann.priority().strip();
            }
            current = current.getEnclosingClass();
        }
        return null;
    }

    private static @Nullable Class<?> resolveSourceClass(@Nullable TestSource source) {
        if (source instanceof MethodSource) {
            return resolveJavaClass((MethodSource) source);
        }
        if (source instanceof ClassSource) {
            return resolveJavaClass((ClassSource) source);
        }
        return null;
    }

    private static String nonBlankOr(@Nullable String preferred, String fallback) {
        String trimmed = nonBlankOrNull(preferred);
        return trimmed != null ? trimmed : fallback;
    }

    private static @Nullable String nonBlankOrNull(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Extracts a normalized relative source path when available. */
    @Nullable String pathOf(TestIdentifier identifier) {
        TestSource source = identifier.getSource().orElse(null);
        if (source == null) {
            return null;
        }
        return switch (source) {
            case FileSource file -> ManifestFormat.sanitizePath(relativize(file.getFile().toPath()));
            case MethodSource method -> resolveClassPath(method.getClassName());
            case ClassSource type -> resolveClassPath(type.getClassName());
            default -> null;
        };
    }

    /** Collects normalized tags from the identifier and its ancestors in {@code plan}. */
    List<String> tagsOf(TestIdentifier identifier, @Nullable TestPlan plan) {
        List<String> collected = new ArrayList<>();
        for (TestTag tag : identifier.getTags()) {
            collected.add(tag.getName());
        }
        if (plan != null) {
            Optional<TestIdentifier> parent = plan.getParent(identifier);
            while (parent.isPresent()) {
                for (TestTag tag : parent.get().getTags()) {
                    collected.add(tag.getName());
                }
                parent = plan.getParent(parent.get());
            }
        }
        collectVeridgerCaseTags(identifier.getSource().orElse(null), collected);
        return ManifestFormat.normalizeTags(collected);
    }

    private static void collectVeridgerCaseTags(@Nullable TestSource source, List<String> out) {
        if (source instanceof MethodSource ms) {
            Method method = resolveJavaMethod(ms);
            if (method != null) {
                addVeridgerCaseTags(method.getAnnotation(VeridgerCase.class), out);
            }
            collectClassHierarchyVeridgerCaseTags(resolveJavaClass(ms), out);
        } else if (source instanceof ClassSource) {
            collectClassHierarchyVeridgerCaseTags(resolveJavaClass((ClassSource) source), out);
        }
    }

    private static void collectClassHierarchyVeridgerCaseTags(@Nullable Class<?> type, List<String> out) {
        Class<?> current = type;
        while (current != null) {
            addVeridgerCaseTags(current.getAnnotation(VeridgerCase.class), out);
            current = current.getEnclosingClass();
        }
    }

    private static void addVeridgerCaseTags(@Nullable VeridgerCase annotation, List<String> out) {
        if (annotation == null) {
            return;
        }
        Collections.addAll(out, annotation.tags());
    }

    /**
     * Returns true when the method that {@code identifier} belongs to in {@code plan}, or any enclosing class, carries
     * {@code @Disabled} or {@code @Ignore}.
     */
    boolean isDisabledInSource(TestIdentifier identifier, @Nullable TestPlan plan) {
        TestIdentifier declaring = declaringTest(identifier, plan);
        if (hasDisabledAnnotationOnSource(declaring.getSource().orElse(null))) {
            return true;
        }
        if (plan != null) {
            Optional<TestIdentifier> parent = plan.getParent(declaring);
            while (parent.isPresent()) {
                if (hasDisabledAnnotationOnSource(parent.get().getSource().orElse(null))) {
                    return true;
                }
                parent = plan.getParent(parent.get());
            }
        }
        return false;
    }

    /** Returns true when the method carries a JUnit retry template annotation (e.g. {@code @RetryingTest}). */
    boolean isRetryTemplateMethod(MethodSource source) {
        Method method = resolveJavaMethod(source);
        if (method == null) {
            return false;
        }
        for (Annotation annotation : method.getAnnotations()) {
            String simple = annotation.annotationType().getSimpleName();
            if ("RetryingTest".equals(simple)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasDisabledAnnotationOnSource(@Nullable TestSource source) {
        if (source instanceof MethodSource ms) {
            Method method = resolveJavaMethod(ms);
            if (method != null && hasDisabledAnnotation(method.getAnnotations())) {
                return true;
            }
            return hasDisabledAnnotationOnClassHierarchy(resolveJavaClass(ms));
        }
        if (source instanceof ClassSource) {
            return hasDisabledAnnotationOnClassHierarchy(resolveJavaClass((ClassSource) source));
        }
        return false;
    }

    private static boolean hasDisabledAnnotationOnClassHierarchy(@Nullable Class<?> type) {
        Class<?> current = type;
        while (current != null) {
            if (hasDisabledAnnotation(current.getAnnotations())) {
                return true;
            }
            current = current.getEnclosingClass();
        }
        return false;
    }

    private static boolean hasDisabledAnnotation(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            if (DISABLED_ANNOTATIONS.contains(annotation.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The method of {@code source}, or null when its class or method cannot be found. A {@link LinkageError} (a class that
     * is found but cannot be linked) is not a missing method: it propagates.
     */
    private static @Nullable Method resolveJavaMethod(MethodSource source) {
        try {
            return source.getJavaMethod();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    private static @Nullable Class<?> resolveJavaClass(MethodSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    private static @Nullable Class<?> resolveJavaClass(ClassSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException unavailable) {
            return null;
        }
    }

    private @Nullable String resolveClassPath(String className) {
        int nested = className.indexOf('$');
        String topLevel = nested >= 0 ? className.substring(0, nested) : className;
        String basePath = topLevel.replace('.', '/');
        if (projectRoot != null) {
            for (String rootDir : sourceRoots) {
                for (String ext : SOURCE_EXTENSIONS) {
                    Path candidate = projectRoot.resolve(rootDir).resolve(basePath + ext).normalize();
                    if (candidate.startsWith(projectRoot)
                            && Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                        return ManifestFormat.sanitizePath(relativize(candidate));
                    }
                }
            }
        }
        return ManifestFormat.sanitizePath(basePath + ".java");
    }

    private String relativize(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        if (projectRoot != null && normalized.startsWith(projectRoot)) {
            return projectRoot.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.getFileName().toString();
    }

    static String simpleParameterList(@Nullable String parameterTypes) {
        if (parameterTypes == null || parameterTypes.isBlank()) {
            return "";
        }
        String[] parts = parameterTypes.split(",");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(simpleParameterType(parts[i]));
        }
        return out.toString();
    }

    private static String simpleParameterType(String rawToken) {
        String token = rawToken.strip();
        if (token.isEmpty()) {
            return "";
        }
        int dims = 0;
        while (dims < token.length() && token.charAt(dims) == '[') {
            dims++;
        }
        String base;
        if (dims > 0) {
            String rest = token.substring(dims);
            if (rest.startsWith("L") && rest.endsWith(";") && rest.length() > 2) {
                base = rest.substring(1, rest.length() - 1);
            } else if (rest.length() == 1) {
                base = decodePrimitiveDescriptor(rest.charAt(0));
            } else {
                base = rest;
            }
        } else {
            while (token.endsWith("[]")) {
                dims++;
                token = token.substring(0, token.length() - 2).strip();
            }
            base = token;
        }
        int lastSep = Math.max(base.lastIndexOf('.'), base.lastIndexOf('$'));
        String simple = lastSep >= 0 ? base.substring(lastSep + 1) : base;
        if (dims == 0) {
            return simple;
        }
        return simple + "[]".repeat(dims);
    }

    private static String decodePrimitiveDescriptor(char descriptor) {
        return switch (descriptor) {
            case 'Z' -> "boolean";
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'D' -> "double";
            case 'F' -> "float";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'S' -> "short";
            default -> String.valueOf(descriptor);
        };
    }

    static String invocationSuffix(TestIdentifier identifier) {
        UniqueId uid = identifier.getUniqueIdObject();
        List<String> parts = new ArrayList<>();
        for (UniqueId.Segment segment : uid.getSegments()) {
            String type = segment.getType();
            if ("test-template-invocation".equals(type)
                    || "dynamic-container".equals(type)
                    || "dynamic-test".equals(type)) {
                parts.add(segment.getValue());
            }
        }
        return String.join("/", parts);
    }

    static List<String> parseSourceRoots(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_SOURCE_ROOTS;
        }
        List<String> parsed = new ArrayList<>();
        for (String item : raw.split(",")) {
            String trimmed = item.strip();
            if (!trimmed.isEmpty()) {
                parsed.add(trimmed);
            }
        }
        return parsed.isEmpty() ? DEFAULT_SOURCE_ROOTS : parsed;
    }
}
