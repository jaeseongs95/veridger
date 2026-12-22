// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestTag;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.FileSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;

class JUnitKeyBuilderTest {

    @TempDir
    Path tmp;

    @Retention(RetentionPolicy.RUNTIME)
    @interface RetryingTest {
    }

    @VeridgerCase(kind = "INT", priority = "P2")
    static class FixtureClass {
        @RetryingTest
        void flakyMethod(String a, int b) {
            // fixture signature only
        }

        void normalMethod() {
            // fixture signature only
        }

        @VeridgerCase(
                kind = "SEC",
                testRef = "auth.guard.expired",
                title = "Rejects expired token (ACME-S-0001)",
                purpose = "Ensures expired tokens are refused",
                preconditions = "Signed token older than TTL",
                steps = "1. Call endpoint\n2. Check 401",
                expectedResult = "HTTP 401 returned",
                priority = "P1",
                tags = {"security"})
        void richMetadataMethod() {
            // fixture signature only
        }

        void arrayAndNestedParams(String[] labels, int[][] matrix, byte[] raw, java.util.Map.Entry<String, Integer> entry,
                java.util.Map.Entry<String, Integer>[] entries, boolean[] flags, char[] chars, double[] dbls,
                float[] flts, long[] longs, short[] shorts) {
            // fixture signature only
        }
    }

    @Disabled("class disabled")
    static class DisabledOuter {
        class Inner {
            void innerMethod() {
                // fixture signature only
            }
        }
    }

    /** A class that loads, but one of whose methods names a class that the loader of {@link HidingLoader} cannot find. */
    static class LinkageFixture {
        void target() {
            // fixture signature only
        }

        void needsMissing(MissingDependency dependency) {
            Objects.requireNonNull(dependency);
        }
    }

    static class MissingDependency {
    }

    /** Defines {@link LinkageFixture} itself and cannot find {@link MissingDependency}: the fixture loads but cannot be linked. */
    private static final class HidingLoader extends ClassLoader {
        HidingLoader() {
            super(JUnitKeyBuilderTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(MissingDependency.class.getName())) {
                throw new ClassNotFoundException(name);
            }
            if (!name.equals(LinkageFixture.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                byte[] bytes;
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    bytes = Objects.requireNonNull(in, name).readAllBytes();
                } catch (IOException unreadable) {
                    throw new ClassNotFoundException(name, unreadable);
                }
                return defineClass(name, bytes, 0, bytes.length);
            }
        }
    }

    private static final class StubDescriptor extends AbstractTestDescriptor {
        private final Type type;
        private final Set<TestTag> tags;

        StubDescriptor(UniqueId id, String displayName, org.junit.platform.engine.@Nullable TestSource source,
                Type type, Set<TestTag> tags) {
            super(id, displayName, source);
            this.type = type;
            this.tags = tags;
        }

        @Override
        public Type getType() {
            return type;
        }

        @Override
        public Set<TestTag> getTags() {
            return tags;
        }
    }

    @Test
    @DisplayName("Builds stable test_refs, QA metadata, paths, and disabled flags across MethodSource, ClassSource, FileSource, and UniqueId fallback")
    void buildsKeysAcrossAllTestSources() throws Exception {
        Path sourceFile = tmp.resolve("custom-tests/org/veridger/adapter/junit5/JUnitKeyBuilderTest.java");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, "// stub\n");

        JUnitKeyBuilder builder = new JUnitKeyBuilder(tmp, JUnitKeyBuilder.parseSourceRoots("custom-tests, "), TestKindMap.parse(""));

        UniqueId retryId = UniqueId.forEngine("junit-jupiter")
                .append("class", FixtureClass.class.getName())
                .append("test-template", "flakyMethod(String, int)")
                .append("test-template-invocation", "#2");
        TestIdentifier retryIdent = TestIdentifier.from(new StubDescriptor(
                retryId, "[2]",
                MethodSource.from(FixtureClass.class.getName(), "flakyMethod", "java.lang.String, int"),
                TestDescriptor.Type.TEST, Set.of(TestTag.create("retry"))));
        assertThat(builder.keyOf(retryIdent))
                .as("@RetryingTest folds all template invocations onto one base test_ref")
                .isEqualTo(FixtureClass.class.getName() + ".flakyMethod(String, int)");
        assertThat(builder.pathOf(retryIdent))
                .isEqualTo("custom-tests/org/veridger/adapter/junit5/JUnitKeyBuilderTest.java");
        assertThat(builder.tagsOf(retryIdent, null)).containsExactly("retry");

        // Class-level @VeridgerCase(kind = "INT", priority = "P2") is inherited by normalMethod()
        TestIdentifier normalMethod = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("junit-jupiter").append("method", "normalMethod()"),
                "normalMethod()", MethodSource.from(FixtureClass.class.getName(), "normalMethod"),
                TestDescriptor.Type.TEST, Set.of()));
        ManifestFormat.CaseEntry normalEntry = builder.buildCaseEntry(normalMethod, null, "junit5", false);
        assertThat(normalEntry.caseKind()).isEqualTo("INT");
        assertThat(normalEntry.priority()).isEqualTo("P2");
        assertThat(normalEntry.title()).isEqualTo("normalMethod()");
        assertThat(normalEntry.purpose()).isEqualTo("normalMethod()");
        assertThat(builder.titleOf(normalMethod)).isEqualTo("normalMethod()");
        assertThat(builder.isDisabledInSource(normalMethod, null)).isFalse();

        // Method-level @VeridgerCase overrides class-level kind and priority and supplies full QA fields
        TestIdentifier richMethod = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("junit-jupiter").append("method", "richMetadataMethod()"),
                "richMetadataMethod()", MethodSource.from(FixtureClass.class.getName(), "richMetadataMethod"),
                TestDescriptor.Type.TEST, Set.of()));
        ManifestFormat.CaseEntry richEntry = builder.buildCaseEntry(richMethod, null, "junit5", false);
        assertThat(richEntry.caseKind()).isEqualTo("SEC");
        assertThat(richEntry.testRef()).isEqualTo("auth.guard.expired");
        assertThat(richEntry.title()).isEqualTo("Rejects expired token (ACME-S-0001)");
        assertThat(richEntry.purpose()).isEqualTo("Ensures expired tokens are refused");
        assertThat(richEntry.preconditions()).isEqualTo("Signed token older than TTL");
        assertThat(richEntry.steps()).isEqualTo("1. Call endpoint\n2. Check 401");
        assertThat(richEntry.expectedResult()).isEqualTo("HTTP 401 returned");
        assertThat(richEntry.priority()).isEqualTo("P1");
        assertThat(richEntry.tags()).containsExactly("security");

        UniqueId classId = UniqueId.forEngine("vintage")
                .append("class", FixtureClass.class.getName())
                .append("dynamic-container", "#1")
                .append("dynamic-test", "#3");
        TestIdentifier classIdent = TestIdentifier.from(new StubDescriptor(
                classId, "scenario", ClassSource.from(FixtureClass.class),
                TestDescriptor.Type.TEST, Set.of()));
        // A test whose source is a class is the class: the display name is the title, the invocation folds into it,
        // and its own result bucket keeps a failing invocation from folding with a passing one into a flaky PASS.
        assertThat(builder.keyOf(classIdent)).isEqualTo(FixtureClass.class.getName());
        assertThat(builder.titleOf(classIdent)).isEqualTo("scenario");
        UniqueId otherInvocation = UniqueId.forEngine("vintage").append("class", FixtureClass.class.getName())
                .append("dynamic-container", "#1").append("dynamic-test", "#4");
        TestIdentifier classOther = TestIdentifier.from(new StubDescriptor(otherInvocation, "scenario",
                ClassSource.from(FixtureClass.class), TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(classOther)).isEqualTo(builder.keyOf(classIdent));
        assertThat(builder.invocationBucket(classOther, null)).isNotEqualTo(builder.invocationBucket(classIdent, null));
        ManifestFormat.ResultFold folded = new ManifestFormat.ResultFold(builder.keyOf(classIdent));
        folded.addInvocationAttempt(builder.invocationBucket(classIdent, null), ManifestFormat.Outcome.FAIL, 1L, "boom");
        folded.addInvocationAttempt(builder.invocationBucket(classOther, null), ManifestFormat.Outcome.PASS, 1L, null);
        assertThat(folded.toResult().outcome()).isEqualTo(ManifestFormat.Outcome.FAIL);
        assertThat(folded.toResult().flaky()).isFalse();
        assertThat(builder.pathOf(classIdent))
                .isEqualTo("custom-tests/org/veridger/adapter/junit5/JUnitKeyBuilderTest.java");
        assertThat(builder.buildCaseEntry(classIdent, null, "junit5", false).caseKind()).isEqualTo("INT");

        TestIdentifier classSameName = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("vintage").append("class", FixtureClass.class.getName()),
                FixtureClass.class.getName(), ClassSource.from(FixtureClass.class),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(classSameName)).isEqualTo(FixtureClass.class.getName());

        Path specFile = tmp.resolve("specs/checkout.feature");
        Files.createDirectories(specFile.getParent());
        Files.writeString(specFile, "Feature: checkout\n");
        TestIdentifier fileIdent = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("cucumber").append("feature", "checkout"),
                "applies coupon", FileSource.from(specFile.toFile()),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(fileIdent)).isEqualTo("specs/checkout.feature");
        assertThat(builder.titleOf(fileIdent)).isEqualTo("applies coupon");
        assertThat(builder.pathOf(fileIdent)).isEqualTo("specs/checkout.feature");

        TestIdentifier noSourceIdent = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("custom").append("case", "alpha"),
                "alpha", null, TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(noSourceIdent)).isEqualTo("[engine:custom]/[case:alpha]");
        assertThat(builder.titleOf(noSourceIdent)).isEqualTo("alpha");
        assertThat(builder.pathOf(noSourceIdent)).isNull();

        TestIdentifier nestedDisabled = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("junit-jupiter").append("method", "innerMethod"),
                "innerMethod()", MethodSource.from(DisabledOuter.Inner.class.getName(), "innerMethod"),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.isDisabledInSource(nestedDisabled, null)).isTrue();

        TestIdentifier missingClassMethod = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("custom").append("method", "gone"),
                "gone()", MethodSource.from("org.nonexistent.MissingClass", "gone"),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.isDisabledInSource(missingClassMethod, null)).isFalse();
        assertThat(builder.pathOf(missingClassMethod)).isEqualTo("org/nonexistent/MissingClass.java");

        TestIdentifier missingClassSource = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("custom").append("class", "org.nonexistent.MissingClass"),
                "org.nonexistent.MissingClass runs", ClassSource.from("org.nonexistent.MissingClass"),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(missingClassSource)).isEqualTo("org.nonexistent.MissingClass");
        assertThat(builder.isDisabledInSource(missingClassSource, null)).isFalse();

        JUnitKeyBuilder noRootBuilder = new JUnitKeyBuilder(null, null, TestKindMap.parse(""));
        assertThat(noRootBuilder.pathOf(fileIdent)).isEqualTo("checkout.feature");
        assertThat(noRootBuilder.pathOf(normalMethod)).endsWith("JUnitKeyBuilderTest.java");

        assertThat(JUnitKeyBuilder.parseSourceRoots(null)).contains("src/test/java");
        assertThat(JUnitKeyBuilder.parseSourceRoots(" , ")).contains("src/test/java");
        assertThat(JUnitKeyBuilder.simpleParameterList("java.lang.String, int, com.example.Foo[]"))
                .isEqualTo("String, int, Foo[]");

        // JVM Class.getName() descriptors from real MethodSource.from(Class, Method) match Java source simple names
        var arrayMethod = FixtureClass.class.getDeclaredMethod("arrayAndNestedParams",
                String[].class, int[][].class, byte[].class, java.util.Map.Entry.class, java.util.Map.Entry[].class,
                boolean[].class, char[].class, double[].class, float[].class, long[].class, short[].class);
        TestIdentifier arrayIdent = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("junit-jupiter").append("method", "arrayAndNestedParams"),
                "arrayAndNestedParams", MethodSource.from(FixtureClass.class, arrayMethod),
                TestDescriptor.Type.TEST, Set.of()));
        assertThat(builder.keyOf(arrayIdent)).isEqualTo(FixtureClass.class.getName()
                + ".arrayAndNestedParams(String[], int[][], byte[], Entry, Entry[], boolean[], char[], double[], float[], long[], short[])");
    }

    @Test
    @DisplayName("A test class that loads but cannot be linked fails the key with its LinkageError instead of passing for a missing class")
    void aLinkageErrorPropagates() {
        TestIdentifier target = TestIdentifier.from(new StubDescriptor(
                UniqueId.forEngine("junit-jupiter").append("method", "target()"), "target()",
                MethodSource.from(LinkageFixture.class.getName(), "target"), TestDescriptor.Type.TEST, Set.of()));
        JUnitKeyBuilder builder = new JUnitKeyBuilder(tmp, null, TestKindMap.parse(""));
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(new HidingLoader());
        try {
            assertThatThrownBy(() -> builder.keyOf(target)).isInstanceOf(LinkageError.class)
                    .hasMessageContaining(MissingDependency.class.getName().replace('.', '/'));
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    @DisplayName("A declared kind is held to the kind code rule, as the JavaScript and pytest adapters hold it; a valid one wins over the kind map")
    void aDeclaredKindIsValidated() {
        TestKindMap kinds = TestKindMap.parse("** = INT\n");
        assertThat(kinds.resolve(" SEC ", "src/test/java/A.java")).isEqualTo("SEC");
        assertThat(kinds.resolve(null, "src/test/java/A.java")).isEqualTo("INT");
        for (String invalid : new String[] { "it", "Int", "1UNIT", "UNIT-1", "A".repeat(33) }) {
            assertThatThrownBy(() -> kinds.resolve(invalid, "src/test/java/A.java")).as(invalid)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("invalid case_kind");
        }
    }
}
