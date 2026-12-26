// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.Filter;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Discovers JUnit Platform tests without executing them and writes them as a file of the Veridger test manifest v3
 * ({@code kind="test"}), without any network call. A test that the source switches off ({@code @Disabled}, {@code @Ignore})
 * gets {@code "disabled":true}. When what the tests declare is wrong, no file is written, the file of an earlier discovery is
 * cleared, and the exception names every problem.
 *
 * <p>The tag filters are the ones the build gives the test run: {@code --include-tag}/{@code --exclude-tag} name one
 * JUnit Platform tag expression each, {@code --include-tags}/{@code --exclude-tags} a comma-separated list of them (a
 * comma inside parentheses does not separate), as Maven passes its {@code groups} and {@code excludedGroups}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VeridgerJUnitDiscovery {

    public static final String DEFAULT_TOOL_NAME = "veridger-junit5-discovery";

    /** The types of the segment of a unique id that names a class template, such as a parameterized class: top-level and nested. */
    private static final Set<String> CLASS_TEMPLATES = Set.of("class-template", "nested-class-template");

    /**
     * CLI entry point:
     * {@code --out=<file> [--root=<dir>] [--framework=<name>] [--suite=<name>] [--tool=<name>]
     * [--tool-version=<ver>] [--source-roots=<dir1,dir2>] [--select-package=<pkg>...] [--select-class=<fqcn>...]
     * [--classpath-root=<path>...] [--include-tag=<tag>...] [--exclude-tag=<tag>...] [--include-tags=<tags>]
     * [--exclude-tags=<tags>]}.
     */
    public static void main(String[] args) throws IOException {
        run(args);
    }

    /** Executes discovery from CLI arguments and returns the number of tests written. */
    public static int run(String[] args) throws IOException {
        String out = null;
        Path projectRoot = Path.of("").toAbsolutePath().normalize();
        String framework = null;
        String suite = null;
        String tool = DEFAULT_TOOL_NAME;
        String toolVersion = ManifestFormat.DEFAULT_TOOL_VERSION;
        List<String> sourceRoots = null;
        List<String> packages = new ArrayList<>();
        List<String> classes = new ArrayList<>();
        List<Path> classpathRoots = new ArrayList<>();
        List<String> includeTags = new ArrayList<>();
        List<String> excludeTags = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--out=")) {
                out = arg.substring("--out=".length());
            } else if (arg.startsWith("--root=")) {
                projectRoot = SafeFileWriter.normalized(Path.of(arg.substring("--root=".length())));
            } else if (arg.startsWith("--framework=")) {
                framework = arg.substring("--framework=".length());
            } else if (arg.startsWith("--suite=")) {
                suite = arg.substring("--suite=".length());
            } else if (arg.startsWith("--tool=")) {
                tool = arg.substring("--tool=".length());
            } else if (arg.startsWith("--tool-version=")) {
                toolVersion = arg.substring("--tool-version=".length());
            } else if (arg.startsWith("--source-roots=")) {
                sourceRoots = JUnitTests.parseSourceRoots(arg.substring("--source-roots=".length()));
            } else if (arg.startsWith("--select-package=")) {
                packages.add(arg.substring("--select-package=".length()));
            } else if (arg.startsWith("--select-class=")) {
                classes.add(arg.substring("--select-class=".length()));
            } else if (arg.startsWith("--classpath-root=")) {
                classpathRoots.add(SafeFileWriter.normalized(Path.of(arg.substring("--classpath-root=".length()))));
            } else if (arg.startsWith("--include-tag=")) {
                String tag = arg.substring("--include-tag=".length()).strip();
                if (tag.isEmpty()) {
                    throw new IllegalArgumentException("--include-tag must not be blank");
                }
                includeTags.add(tag);
            } else if (arg.startsWith("--exclude-tag=")) {
                String tag = arg.substring("--exclude-tag=".length()).strip();
                if (tag.isEmpty()) {
                    throw new IllegalArgumentException("--exclude-tag must not be blank");
                }
                excludeTags.add(tag);
            } else if (arg.startsWith("--include-tags=")) {
                addSplitTags(arg.substring("--include-tags=".length()), includeTags);
            } else if (arg.startsWith("--exclude-tags=")) {
                addSplitTags(arg.substring("--exclude-tags=".length()), excludeTags);
            } else {
                throw new IllegalArgumentException("unknown option: " + arg);
            }
        }
        if (out == null || out.isBlank()) {
            throw new IllegalArgumentException("--out=<file> is required");
        }
        String checkedFramework = Objects.requireNonNullElse(ManifestFormat.sanitizeFramework(framework),
                VeridgerTestExecutionListener.DEFAULT_FRAMEWORK);
        String header = ManifestFormat.formatHeader(tool, toolVersion,
                Objects.requireNonNullElse(ManifestFormat.settingName(suite, "suite"), checkedFramework), null);
        SafeFileWriter.clearStaleOutput(out);

        List<DiscoverySelector> selectors = buildSelectors(packages, classes, classpathRoots);
        LauncherDiscoveryRequestBuilder requestBuilder = LauncherDiscoveryRequestBuilder.request()
                .selectors(selectors);
        if (!includeTags.isEmpty()) {
            requestBuilder.filters(TagFilter.includeTags(includeTags));
        }
        if (!excludeTags.isEmpty()) {
            requestBuilder.filters(TagFilter.excludeTags(excludeTags));
        }
        LauncherDiscoveryRequest request = requestBuilder.build();
        List<TestEntry> tests = discover(request, projectRoot, checkedFramework, sourceRoots);
        SafeFileWriter.writeLinesAtomically(out,
                ManifestFormat.file(header, tests.stream().map(ManifestFormat::formatTest).toList()));
        return tests.size();
    }

    /**
     * Discovers the tests of {@code request} without executing any of them.
     *
     * @param sourceRoots the folders below {@code projectRoot} that hold the sources, or null for the usual ones
     * @throws IllegalStateException with every problem of what the tests declare
     */
    public static List<TestEntry> discover(LauncherDiscoveryRequest request, Path projectRoot, String framework,
            @Nullable List<String> sourceRoots) {
        // The tests of a class template (@ParameterizedClass) come into a plan only with the invocations of the class, which are
        // known when it runs. The tree that the filters of the request go through has them.
        Filter<TestDescriptor> chosen = Filter.composeFilters(request.getPostDiscoveryFilters());
        List<TestDescriptor> inClassTemplates = new ArrayList<>();
        PostDiscoveryFilter keep = descriptor -> {
            if (isMethodOfClassTemplate(descriptor) && chosen.apply(descriptor).included()) {
                inClassTemplates.add(descriptor);
            }
            return FilterResult.included(null);
        };
        Launcher launcher = LauncherFactory.create(LauncherConfig.builder().addPostDiscoveryFilters(keep).build());
        TestPlan plan = launcher.discover(request);
        TestCollection collection = new TestCollection();
        JUnitTests tests = new JUnitTests(projectRoot, sourceRoots == null ? List.of() : sourceRoots, framework, collection);
        for (TestIdentifier root : plan.getRoots()) {
            JUnitTests.testsBelow(plan, root).forEach(id -> tests.add(id, plan));
        }
        for (TestDescriptor descriptor : inClassTemplates) {
            if (descriptor.getSource().orElse(null) instanceof MethodSource method) {
                tests.add(method, ancestors(descriptor).flatMap(around -> around.getSource().stream()).toList());
            }
        }
        collection.requireNoProblems(true);
        return collection.tests();
    }

    private static boolean isMethodOfClassTemplate(TestDescriptor descriptor) {
        return descriptor.getSource().orElse(null) instanceof MethodSource
                && ancestors(descriptor).anyMatch(around -> CLASS_TEMPLATES.contains(around.getUniqueId().getLastSegment().getType()));
    }

    /** The nodes around a node, the nearest one first. */
    private static Stream<TestDescriptor> ancestors(TestDescriptor descriptor) {
        return Stream.iterate(descriptor.getParent(), Optional::isPresent, node -> node.flatMap(TestDescriptor::getParent))
                .flatMap(Optional::stream);
    }

    private static List<DiscoverySelector> buildSelectors(List<String> packages, List<String> classes,
            List<Path> classpathRoots) throws IOException {
        List<DiscoverySelector> selectors = new ArrayList<>();
        for (String pkg : packages) {
            selectors.add(DiscoverySelectors.selectPackage(pkg));
        }
        for (String cls : classes) {
            selectors.add(DiscoverySelectors.selectClass(cls));
        }
        if (!classpathRoots.isEmpty()) {
            Set<Path> roots = new LinkedHashSet<>(classpathRoots);
            selectors.addAll(DiscoverySelectors.selectClasspathRoots(roots));
        }
        if (selectors.isEmpty()) {
            Set<Path> dirs = defaultClasspathDirectories();
            selectors.addAll(DiscoverySelectors.selectClasspathRoots(dirs));
        }
        return selectors;
    }

    private static Set<Path> defaultClasspathDirectories() throws IOException {
        String cp = System.getProperty("java.class.path", "");
        Set<Path> dirs = new LinkedHashSet<>();
        for (String entry : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) {
                continue;
            }
            Path p = SafeFileWriter.normalized(Path.of(entry));
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                dirs.add(p);
            }
        }
        return dirs;
    }

    static void addSplitTags(@Nullable String raw, List<String> target) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                String part = raw.substring(start, i).strip();
                if (!part.isEmpty()) {
                    target.add(part);
                }
                start = i + 1;
            }
        }
        String tail = raw.substring(start).strip();
        if (!tail.isEmpty()) {
            target.add(tail);
        }
    }
}
