// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.Optional;
import java.util.regex.Pattern;
import org.gradle.api.Project;

/**
 * The optional Gradle project properties of the build (-P or gradle.properties). The limits of a machine (test JVMs, heap,
 * processors, database task concurrency) are read only when they are given: no property has a default here, and without one the
 * Gradle default applies. A malformed value fails the configuration with a clear message.
 */
final class BuildProperties {

    private static final Pattern SIZE = Pattern.compile("[1-9][0-9]*[kKmMgG]?");

    private BuildProperties() {
    }

    static Optional<String> ledgerTestProperty(Project project, String name) {
        return Optional.ofNullable(project.getProviders().gradleProperty(name).getOrNull());
    }

    static int positiveInt(String name, String value) {
        int number;
        try {
            number = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(notPositive(name, value), e);
        }
        if (number < 1) {
            throw new IllegalArgumentException(notPositive(name, value));
        }
        return number;
    }

    private static String notPositive(String name, String value) {
        return name + " must be an integer of at least 1, but is '" + value + "'";
    }

    /** The heap size of a test JVM, given as {@code ledger.test.maxHeapSize}. */
    static String heapSize(String value) {
        if (!SIZE.matcher(value).matches()) {
            throw new IllegalArgumentException("ledger.test.maxHeapSize must be a size such as 512m or 1g, but is '" + value + "'");
        }
        return value;
    }
}
