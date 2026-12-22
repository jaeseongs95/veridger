// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Optional;

/**
 * How a host spells the name of a tool: the one thing that the hosts of {@link Intake#ofFlatEvent} do not share. This type and
 * its result, {@link McpToolName}, both belong to this package.
 */
@FunctionalInterface
interface ToolNameReader {

    /** The server and the write tool that the host's tool name stands for, or empty if it is not a ledger write tool. */
    Optional<McpToolName> read(String hostToolName);
}
