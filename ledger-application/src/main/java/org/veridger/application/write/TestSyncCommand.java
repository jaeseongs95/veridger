// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Syncs automated test cases into a project's catalog and optionally links them to one or more active milestones.
 * Milestones are optional: omitting them updates only the project catalog without modifying any milestone links;
 * specifying milestones links synced cases while preserving other milestones' links, and unlinks omitted cases from the
 * specified milestone(s) only when {@code unlinkMissing} is explicitly {@code true} (blocked for CI OIDC callers).
 */
public record TestSyncCommand(String operationKey, String projectId, @Nullable String milestoneId,
        @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
        @Nullable Boolean unlinkMissing, @Nullable List<@Nullable CaseInput> cases,
        @Nullable List<@Nullable RenameInput> renames, TestResultsCommand.@Nullable UploadInput upload,
        @Nullable String ingestId, @Nullable String sourceRef, String reason, @Nullable List<CaseInput> fileCases)
        implements WriteCommand {

    /** Inline sync without file upload. */
    public TestSyncCommand(String operationKey, String projectId, @Nullable String milestoneId,
            @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
            @Nullable Boolean unlinkMissing, @Nullable List<@Nullable CaseInput> cases,
            @Nullable List<@Nullable RenameInput> renames, @Nullable String sourceRef, String reason) {
        this(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, unlinkMissing, cases, renames,
                null, null, sourceRef, reason, null);
    }

    /** Caller-supplied inline, staged upload, or ingest sync. */
    public TestSyncCommand(String operationKey, String projectId, @Nullable String milestoneId,
            @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
            @Nullable Boolean unlinkMissing, @Nullable List<@Nullable CaseInput> cases,
            @Nullable List<@Nullable RenameInput> renames, TestResultsCommand.@Nullable UploadInput upload,
            @Nullable String ingestId, @Nullable String sourceRef, String reason) {
        this(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, unlinkMissing, cases, renames,
                upload, ingestId, sourceRef, reason, null);
    }

    /** The same call with the cases read from the file of {@code ingestId}. */
    TestSyncCommand withFileCases(List<CaseInput> read) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones,
                unlinkMissing, cases, renames, upload, ingestId, sourceRef, reason, List.copyOf(read));
    }

    /** One automated case of the v2 manifest. */
    public record CaseInput(@Nullable String kind, @Nullable String testRef, @Nullable String title,
            @Nullable String purpose, @Nullable String preconditions, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String priority, @Nullable String framework,
            @Nullable String path, @Nullable List<String> tags, @Nullable Boolean disabled) {
    }

    /** A rename: the case that had {@code from} is now the case with {@code to}. */
    public record RenameInput(@Nullable String from, @Nullable String to) {
    }
}
