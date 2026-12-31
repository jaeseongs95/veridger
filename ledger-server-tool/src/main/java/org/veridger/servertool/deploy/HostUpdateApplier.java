// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import org.veridger.commandline.CliOutput;

/**
 * Runs one {@code host-update apply}: the {@link HostUpdateApplyService} of a run is put together by
 * {@link HostUpdateConfiguration}, for its service control works on the folder that the command line names.
 */
@FunctionalInterface
interface HostUpdateApplier {

    HostUpdateApplyResult apply(HostUpdateApplyOptions options, CliOutput output);
}
