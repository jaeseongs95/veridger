// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Discovers JUnit Platform tests without executing them and writes a Veridger test manifest v2 ({@code kind="case"})
 * NDJSON file. Marks source-disabled tests ({@code @Disabled}, {@code @Ignore}) with {@code "disabled":true} and makes
 * zero network calls.
 *
 * <p>The tag filters are the ones the build gives the test run: {@code --include-tag}/{@code --exclude-tag} name one
 * JUnit Platform tag expression each, {@code --include-tags}/{@code --exclude-tags} a comma-separated list of them (a
 * comma inside parentheses does not separate), as Maven passes its {@code groups} and {@code excludedGroups}.
 */
public final class VeridgerJUnitDiscovery {

    public static final String DEFAULT_TOOL_NAME = "veridger-junit5-discovery";

    private VeridgerJUnitDiscovery() {
    }

    /**
     * CLI entry point:
     * {@code --out=<file> [--root=<dir>] [--framework=<name>] [--tool=<name>]
     * [--tool-version=<ver>] [--source-roots=<dir1,dir2>] [--select-package=<pkg>...] [--select-class=<fqcn>...]
     * [--classpath-root=<path>...] [--include-tag=<tag>...] [--exclude-tag=<tag>...] [--include-tags=<tags>]
     * [--exclude-tags=<tags>]}.
     */
    public static void main(String[] args) throws IOException {
        run(args);
    }

    /** Executes discovery from CLI arguments and returns the number of discovered cases written. */
    public static int run(String[] args) throws IOException {
        String out = null;
        Path projectRoot = Path.of("").toAbsolutePath().normalize();
        String framework = VeridgerTestExecutionListener.DEFAULT_FRAMEWORK;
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
                projectRoot = Path.of(arg.substring("--root=".length())).toAbsolutePath().normalize();
            } else if (arg.startsWith("--framework=")) {
                framework = arg.substring("--framework=".length());
            } else if (arg.startsWith("--tool=")) {
                tool = arg.substring("--tool=".length());
            } else if (arg.startsWith("--tool-version=")) {
                toolVersion = arg.substring("--tool-version=".length());
            } else if (arg.startsWith("--source-roots=")) {
                sourceRoots = JUnitKeyBuilder.parseSourceRoots(arg.substring("--source-roots=".length()));
            } else if (arg.startsWith("--select-package=")) {
                packages.add(arg.substring("--select-package=".length()));
            } else if (arg.startsWith("--select-class=")) {
                classes.add(arg.substring("--select-class=".length()));
            } else if (arg.startsWith("--classpath-root=")) {
                classpathRoots.add(Path.of(arg.substring("--classpath-root=".length())).toAbsolutePath().normalize());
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
        List<ManifestFormat.CaseEntry> cases = discover(request, projectRoot, framework, sourceRoots);
        writeManifest(out, tool, toolVersion, cases);
        return cases.size();
    }

    /**
     * Discovers test cases for {@code request} without executing any test; the kind of each case is the declared one or the
     * one of {@link TestKindMap} at {@code projectRoot}, which is required.
     */
    public static List<ManifestFormat.CaseEntry> discover(LauncherDiscoveryRequest request, Path projectRoot,
            @Nullable String framework, @Nullable List<String> sourceRoots) {
        TestKindMap kinds = TestKindMap.load(projectRoot);
        Launcher launcher = LauncherFactory.create();
        TestPlan plan = launcher.discover(request);
        JUnitKeyBuilder keyBuilder = new JUnitKeyBuilder(projectRoot, sourceRoots, kinds);
        String safeFramework = Objects.requireNonNullElse(
                ManifestFormat.sanitizeFramework(
                        framework == null || framework.isBlank() ? VeridgerTestExecutionListener.DEFAULT_FRAMEWORK : framework),
                VeridgerTestExecutionListener.DEFAULT_FRAMEWORK);

        Map<String, ManifestFormat.CaseEntry> byRef = new LinkedHashMap<>();
        for (TestIdentifier root : plan.getRoots()) {
            for (TestIdentifier id : plan.getDescendants(root)) {
                if (id.isTest()) {
                    addCase(byRef, id, plan, keyBuilder, safeFramework);
                } else if (id.isContainer() && hasMethodSource(id) && hasNoTestDescendants(plan, id)) {
                    addCase(byRef, id, plan, keyBuilder, safeFramework);
                }
            }
        }
        return List.copyOf(byRef.values());
    }

    /** Writes discovered cases as a Veridger test manifest v2 NDJSON file atomically. */
    public static Path writeManifest(String outputPath, String tool, String toolVersion,
            List<ManifestFormat.CaseEntry> cases) throws IOException {
        List<String> lines = new ArrayList<>(cases.size() + 1);
        lines.add(ManifestFormat.formatHeader(tool, toolVersion));
        for (ManifestFormat.CaseEntry entry : cases) {
            lines.add(ManifestFormat.formatCase(entry));
        }
        return SafeFileWriter.writeLinesAtomically(outputPath, lines);
    }

    private static void addCase(Map<String, ManifestFormat.CaseEntry> byRef, TestIdentifier id, TestPlan plan,
            JUnitKeyBuilder keyBuilder, String framework) {
        String testRef = keyBuilder.keyOf(id);
        boolean disabled = keyBuilder.isDisabledInSource(id, plan);
        ManifestFormat.CaseEntry existing = byRef.get(testRef);
        if (existing == null) {
            byRef.put(testRef, keyBuilder.buildCaseEntry(id, plan, framework, disabled));
        }
    }

    private static boolean hasMethodSource(TestIdentifier identifier) {
        return identifier.getSource().isPresent() && identifier.getSource().get() instanceof MethodSource;
    }

    private static boolean hasNoTestDescendants(TestPlan plan, TestIdentifier container) {
        return plan.getDescendants(container).stream().noneMatch(TestIdentifier::isTest);
    }

    private static List<DiscoverySelector> buildSelectors(List<String> packages, List<String> classes,
            List<Path> classpathRoots) {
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

    private static Set<Path> defaultClasspathDirectories() {
        String cp = System.getProperty("java.class.path", "");
        Set<Path> dirs = new LinkedHashSet<>();
        for (String entry : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) {
                continue;
            }
            Path p = Path.of(entry).toAbsolutePath().normalize();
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
