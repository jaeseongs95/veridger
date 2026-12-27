// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.TestJobState;

/**
 * Where a call stands that the server carries out by itself: the file it is about, the run of a file of results, who made it,
 * and since when it waits or is being carried out.
 */
public record TestJobProgress(String projectId, String ingestId, @Nullable Run run, String author, String login,
        TestJobState state, Instant acceptedAt, @Nullable Instant startedAt) {

    /** The run that the results of the file belong to. */
    public record Run(String milestoneId, String id, String key, String state) {
    }
}
