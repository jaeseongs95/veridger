// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * The machine as a shared build service of the timed process test tasks ({@link TimedProcessTestsPlugin}): one usage at a time, so
 * the process tests of two such modules never run together. Those tests hold the real programs to the real time limits of the
 * product (the 9 seconds of a hook call, the second that a replaced program's copy is waited for), which a busy machine does not keep.
 */
public abstract class ProcessTestService implements BuildService<BuildServiceParameters.None> {
}
