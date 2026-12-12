// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Syncs the plan of test cases of a milestone from a manifest: every case that the test sources hold (1 to
 * {@value TestSyncOperation#MAX_CASES} through this call), each with its key and whether its source turns it off, and the
 * renames that the author declares. The milestone is named by its id or, failing that, its name.
 */
public record TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
        List<CaseInput> cases, List<RenameInput> renames, String sourceRef, String reason) implements WriteCommand {

    /** One case of the manifest. */
    public record CaseInput(String key, String framework, String name, String path, List<String> tags,
            Boolean disabled) {
    }

    /** A rename: the case that had {@code from} is now the case with {@code to}. */
    public record RenameInput(String from, String to) {
    }
}
