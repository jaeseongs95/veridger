// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Knows the tests of the class templates, such as a parameterized class. Such a test comes into a {@link TestPlan} only with the
 * invocations of its class, which are known when the class runs, and never when the class is skipped or its values cannot be made.
 * The tree of a discovery has it, and a filter is what sees that tree: this one keeps every node and remembers the tests.
 *
 * <p>Registered automatically via {@code META-INF/services/org.junit.platform.launcher.PostDiscoveryFilter}.
 */
public final class ClassTemplateTests implements PostDiscoveryFilter {

    /** The types of the segment of a unique id that names a class template: top-level and nested. */
    private static final Set<String> TEMPLATES = Set.of("class-template", "nested-class-template");

    /**
     * The tests of each class template of the last discovery that has it. A node is equal to the one of the same unique id in an
     * earlier discovery and takes its place. Nothing here keeps a node: the plan of its discovery does, as long as it can run.
     */
    private static final Map<TestDescriptor, List<WeakReference<TestDescriptor>>> SEEN = new WeakHashMap<>();

    /**
     * One test of a class template.
     *
     * @param id      its unique id in the discovery, which names no invocation
     * @param classes the sources of the nodes around it, the nearest one first
     */
    record TemplateTest(UniqueId id, MethodSource method, List<TestSource> classes) {

        /** Whether the test is one of the container, which may be an invocation of its class. */
        boolean isIn(TestIdentifier container) {
            return id.hasPrefix(withoutInvocations(container.getUniqueIdObject()));
        }
    }

    @Override
    public FilterResult apply(TestDescriptor descriptor) {
        // the nodes come from the root on, so a template comes before its tests
        TestDescriptor template = outermostTemplate(descriptor);
        if (template != null) {
            synchronized (SEEN) {
                if (template == descriptor) {
                    SEEN.remove(template);
                    SEEN.put(template, new ArrayList<>());
                } else if (descriptor.getSource().orElse(null) instanceof MethodSource) {
                    SEEN.computeIfAbsent(template, _ -> new ArrayList<>()).add(new WeakReference<>(descriptor));
                }
            }
        }
        return FilterResult.included(null);
    }

    /** The tests of the class templates of a plan that has not run yet, without those that another filter took out of its tree. */
    static List<TemplateTest> of(TestPlan plan) {
        Set<UniqueId> templates = plan.getRoots().stream().flatMap(root -> plan.getDescendants(root).stream())
                .map(TestIdentifier::getUniqueIdObject).filter(ClassTemplateTests::namesATemplate).collect(Collectors.toSet());
        List<TemplateTest> tests = new ArrayList<>();
        synchronized (SEEN) {
            SEEN.forEach((template, seen) -> {
                if (templates.contains(template.getUniqueId())) {
                    // a node that a filter took out has no way to the template any more
                    seen.stream().map(Reference::get).filter(Objects::nonNull).filter(test -> outermostTemplate(test) == template)
                            .forEach(test -> tests.add(new TemplateTest(test.getUniqueId(), (MethodSource) test.getSource().orElseThrow(),
                                    ancestors(test).flatMap(around -> around.getSource().stream()).toList())));
                }
            });
        }
        return tests;
    }

    /** The class template that a node is or stands in, the outermost one when one stands in another, or null. */
    private static @Nullable TestDescriptor outermostTemplate(TestDescriptor descriptor) {
        return Stream.concat(Stream.of(descriptor), ancestors(descriptor)).filter(node -> namesATemplate(node.getUniqueId()))
                .reduce((_, outer) -> outer).orElse(null);
    }

    private static boolean namesATemplate(UniqueId id) {
        return TEMPLATES.contains(id.getLastSegment().getType());
    }

    /** The nodes around a node, the nearest one first. */
    private static Stream<TestDescriptor> ancestors(TestDescriptor descriptor) {
        return Stream.iterate(descriptor.getParent(), Optional::isPresent, node -> node.flatMap(TestDescriptor::getParent))
                .flatMap(Optional::stream);
    }

    private static UniqueId withoutInvocations(UniqueId id) {
        List<UniqueId.Segment> segments = id.getSegments().stream()
                .filter(segment -> !JUnitTests.CLASS_INVOCATION.equals(segment.getType())).toList();
        UniqueId stripped = UniqueId.root(segments.getFirst().getType(), segments.getFirst().getValue());
        for (UniqueId.Segment segment : segments.subList(1, segments.size())) {
            stripped = stripped.append(segment);
        }
        return stripped;
    }
}
