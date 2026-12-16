// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Syncs automated test cases into a project's catalog and optionally links them to one or more active milestones.
 * Milestones are optional: omitting them updates only the project catalog without modifying any milestone links;
 * specifying milestones links synced cases while preserving other milestones' links, and unlinks omitted cases from the
 * specified milestone(s) only when {@code unlinkMissing} is explicitly {@code true} (blocked for CI OIDC callers).
 */
public record TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
        List<String> milestoneIds, List<String> milestones, Boolean unlinkMissing, List<CaseInput> cases,
        List<RenameInput> renames, TestResultsCommand.UploadInput upload, String ingestId, String sourceRef,
        String reason, List<CaseInput> fileCases) implements WriteCommand {

    /** Inline sync without file upload. */
    public TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
            List<String> milestoneIds, List<String> milestones, Boolean unlinkMissing, List<CaseInput> cases,
            List<RenameInput> renames, String sourceRef, String reason) {
        this(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, unlinkMissing, cases, renames,
                null, null, sourceRef, reason, null);
    }

    /** Caller-supplied inline, staged upload, or ingest sync. */
    public TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
            List<String> milestoneIds, List<String> milestones, Boolean unlinkMissing, List<CaseInput> cases,
            List<RenameInput> renames, TestResultsCommand.UploadInput upload, String ingestId, String sourceRef,
            String reason) {
        this(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, unlinkMissing, cases, renames,
                upload, ingestId, sourceRef, reason, null);
    }

    /** The same call with the cases read from the file of {@code ingestId}. */
    TestSyncCommand withFileCases(List<CaseInput> read) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones,
                unlinkMissing, cases, renames, upload, ingestId, sourceRef, reason, List.copyOf(read));
    }

    /** One automated case of the v2 manifest. */
    public record CaseInput(String kind, String testRef, String title, String purpose, String preconditions,
            String steps, String expectedResult, String priority, String framework, String path, List<String> tags,
            Boolean disabled) {
    }

    /** A rename: the case that had {@code from} is now the case with {@code to}. */
    public record RenameInput(String from, String to) {
    }
}
