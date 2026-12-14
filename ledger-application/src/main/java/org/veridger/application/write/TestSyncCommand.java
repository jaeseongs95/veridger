// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;

/**
 * Syncs the plan of test cases of a milestone from a manifest: every case that the test sources hold, each with its key and
 * whether its source turns it off, and the renames that the author declares. The milestone is named by its id or, failing that,
 * its name. The manifest comes in one of three ways: written inline in {@code cases} (1 to {@value TestSyncOperation#MAX_CASES});
 * with {@code upload}, which stages a file of the manifest whose bytes come over HTTP; or with {@code ingestId}, which reads that
 * file and syncs the plan from it. The renames are written inline, with {@code cases} or with {@code ingestId}.
 *
 * <p>{@code fileCases} is never given by a caller: it holds the cases read from the file of {@code ingestId}, which
 * {@code TestManifestService} reads outside any transaction before it syncs.
 */
public record TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
        List<CaseInput> cases, List<RenameInput> renames, TestResultsCommand.UploadInput upload, String ingestId,
        String sourceRef, String reason, List<CaseInput> fileCases) implements WriteCommand {

    /** A manifest written inline, as the tools wrote it before files could be uploaded. */
    public TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
            List<CaseInput> cases, List<RenameInput> renames, String sourceRef, String reason) {
        this(operationKey, projectId, milestoneId, milestone, cases, renames, null, null, sourceRef, reason, null);
    }

    /** A manifest written inline, staged as a file, or read from the staged file, as a caller writes it. */
    public TestSyncCommand(String operationKey, String projectId, String milestoneId, String milestone,
            List<CaseInput> cases, List<RenameInput> renames, TestResultsCommand.UploadInput upload, String ingestId,
            String sourceRef, String reason) {
        this(operationKey, projectId, milestoneId, milestone, cases, renames, upload, ingestId, sourceRef, reason, null);
    }

    /** The same call with the cases read from the file of {@code ingestId}. */
    TestSyncCommand withFileCases(List<CaseInput> read) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, cases, renames, upload, ingestId,
                sourceRef, reason, List.copyOf(read));
    }

    /** One case of the manifest. */
    public record CaseInput(String key, String framework, String name, String path, List<String> tags,
            Boolean disabled) {
    }

    /** A rename: the case that had {@code from} is now the case with {@code to}. */
    public record RenameInput(String from, String to) {
    }
}
