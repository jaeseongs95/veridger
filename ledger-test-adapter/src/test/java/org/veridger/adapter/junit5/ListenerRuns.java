// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Launches of fixture classes in the JVM of a test. The launcher finds the listener through the service loader, as in a build, and
 * the settings of the listener are parameters of the launch, so tests that run at the same time share none.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ListenerRuns {

    /** The test task runs classes in parallel; a launch runs its fixture classes one after another (a shared count). */
    private static final String PARALLEL_ENABLED = "junit.jupiter.execution.parallel.enabled";

    /** Every setting of the listener that the system properties of this JVM may hold: it may run with the adapter itself. */
    private static final List<String> SETTINGS = List.of(VeridgerTestExecutionListener.PROP_MANIFEST_OUT,
            VeridgerTestExecutionListener.PROP_RESULTS_OUT, VeridgerTestExecutionListener.PROP_PARTS_DIR,
            VeridgerTestExecutionListener.PROP_PROJECT_ROOT, VeridgerTestExecutionListener.PROP_FRAMEWORK,
            VeridgerTestExecutionListener.PROP_SUITE, VeridgerTestExecutionListener.PROP_VARIANT,
            VeridgerTestExecutionListener.PROP_TOOL_NAME, VeridgerTestExecutionListener.PROP_TOOL_VERSION,
            VeridgerTestExecutionListener.PROP_SOURCE_ROOTS, VeridgerTestExecutionListener.PROP_RUN_ID,
            // not a setting of the listener alone: blank is off for the launcher too
            "junit.platform.execution.dryRun.enabled");

    /** A request with these settings and no others: a setting that is not given is blank, which is none. */
    static LauncherDiscoveryRequest request(Map<String, String> settings, DiscoverySelector... selectors) {
        return builder(settings, selectors).build();
    }

    /** The same for the tests of the suites that the filter chooses. */
    static LauncherDiscoveryRequest request(Map<String, String> settings, PostDiscoveryFilter chosen, Class<?>... suites) {
        return builder(settings, ofClasses(suites)).filters(chosen).build();
    }

    private static LauncherDiscoveryRequestBuilder builder(Map<String, String> settings, DiscoverySelector... selectors) {
        LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request()
                .configurationParameter(PARALLEL_ENABLED, "false").selectors(selectors);
        SETTINGS.forEach(setting -> request.configurationParameter(setting, settings.getOrDefault(setting, "")));
        return request;
    }

    static LauncherDiscoveryRequest request(Map<String, String> settings, Class<?>... suites) {
        return request(settings, ofClasses(suites));
    }

    private static DiscoverySelector[] ofClasses(Class<?>... suites) {
        return Stream.of(suites).map(DiscoverySelectors::selectClass).toArray(DiscoverySelector[]::new);
    }

    static void run(Map<String, String> settings, Class<?>... suites) {
        LauncherFactory.create().execute(request(settings, suites));
    }

    /** The settings of a run that writes its results alone. */
    static Map<String, String> settings(Path root, Path results) {
        return Map.of(VeridgerTestExecutionListener.PROP_PROJECT_ROOT, root.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, results.toString());
    }

    static Map<String, String> settings(Path root, Path manifest, Path results) {
        return Map.of(VeridgerTestExecutionListener.PROP_PROJECT_ROOT, root.toString(),
                VeridgerTestExecutionListener.PROP_MANIFEST_OUT, manifest.toString(),
                VeridgerTestExecutionListener.PROP_RESULTS_OUT, results.toString());
    }
}
