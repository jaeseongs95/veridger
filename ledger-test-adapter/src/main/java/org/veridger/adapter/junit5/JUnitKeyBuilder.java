// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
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
 * Derives stable Veridger v17 test references, QA metadata (case kind, title, purpose, preconditions, steps,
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

    private final Path projectRoot;
    private final List<String> sourceRoots;

    JUnitKeyBuilder(Path projectRoot, List<String> sourceRoots) {
        this.projectRoot = projectRoot == null ? null : projectRoot.toAbsolutePath().normalize();
        this.sourceRoots = sourceRoots == null || sourceRoots.isEmpty()
                ? DEFAULT_SOURCE_ROOTS
                : Collections.unmodifiableList(new ArrayList<>(sourceRoots));
    }

    /** Builds a normalized v2 {@link ManifestFormat.CaseEntry} from {@code identifier} and {@code plan}. */
    ManifestFormat.CaseEntry buildCaseEntry(TestIdentifier identifier, TestPlan plan, String framework,
            String defaultKind, boolean disabled) {
        String testRef = keyOf(identifier);
        VeridgerCase methodAnn = methodAnnotation(identifier);
        String caseKind = resolveCaseKind(identifier, methodAnn, defaultKind);
        String title = resolveTitle(identifier, methodAnn);
        String purpose = nonBlankOr(methodAnn == null ? null : methodAnn.purpose(), title);
        String preconditions = nonBlankOrNull(methodAnn == null ? null : methodAnn.preconditions());
        String steps = nonBlankOrNull(methodAnn == null ? null : methodAnn.steps());
        String expectedResult = nonBlankOrNull(methodAnn == null ? null : methodAnn.expectedResult());
        String priority = resolvePriority(identifier, methodAnn);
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
                pathOf(identifier),
                tagsOf(identifier, plan),
                disabled);
    }

    /** Builds a deterministic Veridger test reference matching Gradle/Surefire JUnit naming conventions. */
    String keyOf(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (!maybeSource.isPresent()) {
            return ManifestFormat.normalizeTestRef(identifier.getUniqueId());
        }
        TestSource source = maybeSource.get();
        if (source instanceof MethodSource) {
            return methodKey(identifier, (MethodSource) source);
        }
        if (source instanceof ClassSource) {
            return classKey(identifier, (ClassSource) source);
        }
        if (source instanceof FileSource) {
            return fileKey(identifier, (FileSource) source);
        }
        return ManifestFormat.normalizeTestRef(identifier.getUniqueId());
    }

    private String methodKey(TestIdentifier identifier, MethodSource ms) {
        String customRef = customMethodTestRef(ms);
        String base = customRef != null
                ? customRef
                : ms.getClassName() + "." + ms.getMethodName()
                        + "(" + simpleParameterList(ms.getMethodParameterTypes()) + ")";
        return ManifestFormat.normalizeTestRef(base);
    }

    /**
     * Returns the sub-invocation bucket key for folding attempts under one method {@code test_ref}. Retry-template
     * methods ({@code @RetryingTest}) return {@code ""} so fail-then-pass retries fold into {@code flaky=true};
     * distinct parameterized/repeated/dynamic invocations return their invocation suffix so any failing sub-invocation
     * marks the folded test case as FAIL/ERROR instead of a false flaky PASS.
     */
    String invocationBucket(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource) {
            if (isRetryTemplateMethod((MethodSource) maybeSource.get())) {
                return "";
            }
            return invocationSuffix(identifier);
        }
        return "";
    }

    private static String customMethodTestRef(MethodSource ms) {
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

    private String classKey(TestIdentifier identifier, ClassSource cs) {
        String cls = cs.getClassName();
        String display = identifier.getDisplayName().strip();
        String base = cls.equals(display) || display.startsWith(cls + " ") ? cls : cls + "." + display;
        return withInvocationSuffix(base, identifier);
    }

    private String fileKey(TestIdentifier identifier, FileSource fs) {
        String base = relativize(fs.getFile().toPath()) + "::" + identifier.getDisplayName().strip();
        return withInvocationSuffix(base, identifier);
    }

    private static String withInvocationSuffix(String base, TestIdentifier identifier) {
        String suffix = invocationSuffix(identifier);
        return ManifestFormat.normalizeTestRef(suffix.isEmpty() ? base : base + "[" + suffix + "]");
    }

    /** Extracts a human-readable QA title ({@link VeridgerCase#title()} when declared, else JUnit display name). */
    String titleOf(TestIdentifier identifier) {
        return resolveTitle(identifier, methodAnnotation(identifier));
    }

    private static String resolveTitle(TestIdentifier identifier, VeridgerCase methodAnn) {
        if (methodAnn != null && !methodAnn.title().isBlank()) {
            return methodAnn.title().strip();
        }
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource && !invocationSuffix(identifier).isEmpty()) {
            MethodSource ms = (MethodSource) maybeSource.get();
            String methodDisplayName = methodDisplayNameAnnotation(ms);
            if (methodDisplayName != null && !methodDisplayName.isBlank()) {
                return methodDisplayName.strip();
            }
            return ms.getMethodName() + "(" + simpleParameterList(ms.getMethodParameterTypes()) + ")";
        }
        return identifier.getDisplayName();
    }

    private static String methodDisplayNameAnnotation(MethodSource ms) {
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

    private static String resolveCaseKind(TestIdentifier identifier, VeridgerCase methodAnn, String defaultKind) {
        if (methodAnn != null && !methodAnn.kind().isBlank()) {
            return ManifestFormat.normalizeCaseKind(methodAnn.kind());
        }
        String inherited = inheritedClassKind(identifier.getSource().orElse(null));
        if (inherited != null) {
            return ManifestFormat.normalizeCaseKind(inherited);
        }
        return ManifestFormat.normalizeCaseKind(defaultKind);
    }

    private static String resolvePriority(TestIdentifier identifier, VeridgerCase methodAnn) {
        if (methodAnn != null && !methodAnn.priority().isBlank()) {
            return ManifestFormat.normalizePriority(methodAnn.priority());
        }
        String inherited = inheritedClassPriority(identifier.getSource().orElse(null));
        return ManifestFormat.normalizePriority(inherited);
    }

    private static VeridgerCase methodAnnotation(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource) {
            Method method = resolveJavaMethod((MethodSource) maybeSource.get());
            if (method != null) {
                return method.getAnnotation(VeridgerCase.class);
            }
        }
        return null;
    }

    private static String inheritedClassKind(TestSource source) {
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

    private static String inheritedClassPriority(TestSource source) {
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

    private static Class<?> resolveSourceClass(TestSource source) {
        if (source instanceof MethodSource) {
            return resolveJavaClass((MethodSource) source);
        }
        if (source instanceof ClassSource) {
            return resolveJavaClass((ClassSource) source);
        }
        return null;
    }

    private static String nonBlankOr(String preferred, String fallback) {
        String trimmed = nonBlankOrNull(preferred);
        return trimmed != null ? trimmed : fallback;
    }

    private static String nonBlankOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Extracts a normalized relative source path when available. */
    String pathOf(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (!maybeSource.isPresent()) {
            return null;
        }
        TestSource source = maybeSource.get();
        if (source instanceof FileSource) {
            return ManifestFormat.sanitizePath(relativize(((FileSource) source).getFile().toPath()));
        }
        if (source instanceof MethodSource) {
            return resolveClassPath(((MethodSource) source).getClassName());
        }
        if (source instanceof ClassSource) {
            return resolveClassPath(((ClassSource) source).getClassName());
        }
        return null;
    }

    /** Collects normalized tags from the identifier and its ancestors in {@code plan}. */
    List<String> tagsOf(TestIdentifier identifier, TestPlan plan) {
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

    private static void collectVeridgerCaseTags(TestSource source, List<String> out) {
        if (source instanceof MethodSource) {
            MethodSource ms = (MethodSource) source;
            Method method = resolveJavaMethod(ms);
            if (method != null) {
                addVeridgerCaseTags(method.getAnnotation(VeridgerCase.class), out);
            }
            collectClassHierarchyVeridgerCaseTags(resolveJavaClass(ms), out);
        } else if (source instanceof ClassSource) {
            collectClassHierarchyVeridgerCaseTags(resolveJavaClass((ClassSource) source), out);
        }
    }

    private static void collectClassHierarchyVeridgerCaseTags(Class<?> type, List<String> out) {
        Class<?> current = type;
        while (current != null) {
            addVeridgerCaseTags(current.getAnnotation(VeridgerCase.class), out);
            current = current.getEnclosingClass();
        }
    }

    private static void addVeridgerCaseTags(VeridgerCase annotation, List<String> out) {
        if (annotation == null) {
            return;
        }
        for (String tag : annotation.tags()) {
            if (tag != null && !tag.isBlank()) {
                out.add(tag);
            }
        }
    }

    /** Returns true when the test method or any enclosing class carries {@code @Disabled} or {@code @Ignore}. */
    boolean isDisabledInSource(TestIdentifier identifier, TestPlan plan) {
        if (hasDisabledAnnotationOnSource(identifier.getSource().orElse(null))) {
            return true;
        }
        if (plan != null) {
            Optional<TestIdentifier> parent = plan.getParent(identifier);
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

    private boolean hasDisabledAnnotationOnSource(TestSource source) {
        if (source instanceof MethodSource) {
            MethodSource ms = (MethodSource) source;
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

    private static boolean hasDisabledAnnotationOnClassHierarchy(Class<?> type) {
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

    private static Method resolveJavaMethod(MethodSource source) {
        try {
            return source.getJavaMethod();
        } catch (PreconditionViolationException | LinkageError unavailable) {
            return null;
        }
    }

    private static Class<?> resolveJavaClass(MethodSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException | LinkageError unavailable) {
            return null;
        }
    }

    private static Class<?> resolveJavaClass(ClassSource source) {
        try {
            return source.getJavaClass();
        } catch (PreconditionViolationException | LinkageError unavailable) {
            return null;
        }
    }

    private String resolveClassPath(String className) {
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

    static String simpleParameterList(String parameterTypes) {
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
        StringBuilder sb = new StringBuilder(simple.length() + dims * 2);
        sb.append(simple);
        for (int d = 0; d < dims; d++) {
            sb.append("[]");
        }
        return sb.toString();
    }

    private static String decodePrimitiveDescriptor(char descriptor) {
        switch (descriptor) {
            case 'Z':
                return "boolean";
            case 'B':
                return "byte";
            case 'C':
                return "char";
            case 'D':
                return "double";
            case 'F':
                return "float";
            case 'I':
                return "int";
            case 'J':
                return "long";
            case 'S':
                return "short";
            default:
                return String.valueOf(descriptor);
        }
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

    static List<String> parseSourceRoots(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_SOURCE_ROOTS;
        }
        List<String> parsed = new ArrayList<>();
        for (String item : Arrays.asList(raw.split(","))) {
            String trimmed = item.strip();
            if (!trimmed.isEmpty()) {
                parsed.add(trimmed);
            }
        }
        return parsed.isEmpty() ? DEFAULT_SOURCE_ROOTS : parsed;
    }
}
