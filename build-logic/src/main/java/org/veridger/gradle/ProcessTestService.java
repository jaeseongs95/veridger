// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * The machine as a shared build service of the process test tasks: one usage at a time, so the process tests of two modules never
 * run together. Those tests start the real programs and hold them to the real time limits of the product (the 9 seconds of a hook
 * call, the second that a replaced program's copy is waited for), which a machine busy with other test JVMs does not keep.
 */
public abstract class ProcessTestService implements BuildService<BuildServiceParameters.None> {
}
