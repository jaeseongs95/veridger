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
 * Derives stable Veridger test case keys, display names, source paths, tags, and source-disabled markers from
 * JUnit Platform {@link TestIdentifier} metadata without depending on engine-specific APIs at compile time.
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

    /** Builds a deterministic Veridger test case key matching Gradle/Surefire JUnit naming conventions. */
    String keyOf(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (!maybeSource.isPresent()) {
            return ManifestFormat.normalizeKey(identifier.getUniqueId());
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
        return ManifestFormat.normalizeKey(identifier.getUniqueId());
    }

    private String methodKey(TestIdentifier identifier, MethodSource ms) {
        String customKey = customMethodKey(ms);
        String base = customKey != null
                ? customKey
                : ms.getClassName() + "." + ms.getMethodName()
                        + "(" + simpleParameterList(ms.getMethodParameterTypes()) + ")";
        if (isRetryTemplateMethod(ms)) {
            return ManifestFormat.normalizeKey(base);
        }
        return withInvocationSuffix(base, identifier);
    }

    private static String customMethodKey(MethodSource ms) {
        Method method = resolveJavaMethod(ms);
        if (method == null) {
            return null;
        }
        VeridgerCase annotation = method.getAnnotation(VeridgerCase.class);
        if (annotation == null || annotation.key().isBlank()) {
            return null;
        }
        return ManifestFormat.normalizeKey(annotation.key());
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
        return ManifestFormat.normalizeKey(suffix.isEmpty() ? base : base + "[" + suffix + "]");
    }

    /** Extracts a human-readable test name ({@link VeridgerCase#name()} when declared, else JUnit display name). */
    String nameOf(TestIdentifier identifier) {
        Optional<TestSource> maybeSource = identifier.getSource();
        if (maybeSource.isPresent() && maybeSource.get() instanceof MethodSource) {
            Method method = resolveJavaMethod((MethodSource) maybeSource.get());
            if (method != null) {
                VeridgerCase annotation = method.getAnnotation(VeridgerCase.class);
                if (annotation != null && !annotation.name().isBlank()) {
                    return annotation.name().strip();
                }
            }
        }
        return identifier.getDisplayName();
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
