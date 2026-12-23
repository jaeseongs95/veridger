// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * The test PostgreSQL instance as a shared build service: its maximum parallel usages bound how many database test tasks run at once.
 * Each test class or cached Spring context isolates itself in its own PostgreSQL schema and each test JVM stays within a small
 * connection budget (at most 10).
 */
public abstract class TestDatabaseService implements BuildService<BuildServiceParameters.None> {
}
