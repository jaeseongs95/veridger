// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * The processors of the machine as a shared build service: its maximum parallel usages bound how many test tasks whose one test JVM
 * has a thread for each processor ({@link ConcurrentClasses#perProcessor}) run at once.
 */
public abstract class TestProcessorsService implements BuildService<BuildServiceParameters.None> {
}
