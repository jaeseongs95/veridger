// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
     * The tests of each class template, by its unique id: those of the last discovery of each thread that has it, as several
     * threads of one JVM may discover the same class at the same time, each with filters of its own. Nothing here keeps a node:
     * the plan of its discovery does, as long as it can run.
     */
    private static final Map<UniqueId, List<Seen>> SEEN = new HashMap<>();

    /** The tests of this very node, which a discovery in this thread has made. */
    private record Seen(WeakReference<TestDescriptor> template, List<WeakReference<TestDescriptor>> tests, long thread) {
    }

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
        // the template itself may never come here: a filter before this one that leaves it out ends the question, and its tests stay
        TestDescriptor template = outermostTemplate(descriptor);
        if (template != null && template != descriptor && descriptor.getSource().orElse(null) instanceof MethodSource) {
            synchronized (SEEN) {
                testsOf(template).add(new WeakReference<>(descriptor));
            }
        }
        return FilterResult.included(null);
    }

    /** The tests seen of this very node; a node that comes for the first time takes the place of the one before it in this thread. */
    private static List<WeakReference<TestDescriptor>> testsOf(TestDescriptor template) {
        List<Seen> ofEveryThread = SEEN.computeIfAbsent(template.getUniqueId(), _ -> new ArrayList<>());
        for (Seen seen : ofEveryThread) {
            if (seen.template().get() == template) {
                return seen.tests();
            }
        }
        long thread = Thread.currentThread().threadId();
        ofEveryThread.removeIf(seen -> seen.thread() == thread || seen.template().get() == null);
        Seen added = new Seen(new WeakReference<>(template), new ArrayList<>(), thread);
        ofEveryThread.add(added);
        return added.tests();
    }

    /**
     * The tests of the class templates of a plan that has not run yet, without those that another filter took out of its tree. The
     * thread that has discovered the plan asks; for another one the last discovery counts.
     */
    static List<TemplateTest> of(TestPlan plan) {
        Set<UniqueId> templates = plan.getRoots().stream().flatMap(root -> plan.getDescendants(root).stream())
                .map(TestIdentifier::getUniqueIdObject).filter(ClassTemplateTests::namesATemplate).collect(Collectors.toSet());
        List<TemplateTest> tests = new ArrayList<>();
        synchronized (SEEN) {
            for (UniqueId id : templates) {
                List<Seen> ofEveryThread = SEEN.getOrDefault(id, List.of());
                Seen seen = ofEveryThread.stream().filter(one -> one.thread() == Thread.currentThread().threadId()).findFirst()
                        .orElse(ofEveryThread.isEmpty() ? null : ofEveryThread.getLast());
                TestDescriptor template = seen == null ? null : seen.template().get();
                if (template != null) {
                    // a node that a filter took out has no way to the template any more
                    seen.tests().stream().map(Reference::get).filter(Objects::nonNull).filter(test -> outermostTemplate(test) == template)
                            .forEach(test -> tests.add(new TemplateTest(test.getUniqueId(), (MethodSource) test.getSource().orElseThrow(),
                                    ancestors(test).flatMap(around -> around.getSource().stream()).toList())));
                }
            }
        }
        // the plan keeps the nodes, and nothing after the first line here reads it
        Reference.reachabilityFence(plan);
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
