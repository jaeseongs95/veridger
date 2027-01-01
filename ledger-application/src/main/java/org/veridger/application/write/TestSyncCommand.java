// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Tells the ledger which tests a suite holds and which cases each of them checks: the links of the suite are replaced by this
 * list, and those of other suites stay. The cases are those that the numbers on the tests name; a sync makes, changes and
 * retires none. With milestones, the cases found in the code are linked to them, and none is taken out.
 *
 * <p>The tests come inline with their {@code suite}, or in a file whose header names the suite.
 */
public record TestSyncCommand(@Nullable String operationKey, String projectId, @Nullable String milestoneId,
        @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
        @Nullable String suite, @Nullable List<@Nullable TestInput> tests, TestResultsCommand.@Nullable UploadInput upload,
        @Nullable String ingestId, @Nullable String sourceRef, String reason, @Nullable FileTests file)
        implements WriteCommand {

    /** Inline sync without file upload. */
    public static TestSyncCommand of(@Nullable String operationKey, String projectId, @Nullable String milestoneId,
            @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
            @Nullable String suite, @Nullable List<@Nullable TestInput> tests, @Nullable String sourceRef, String reason) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, suite, tests, null, null, sourceRef,
                reason, null);
    }

    /** Caller-supplied inline, staged upload, or ingest sync. */
    public static TestSyncCommand of(@Nullable String operationKey, String projectId, @Nullable String milestoneId,
            @Nullable String milestone, @Nullable List<String> milestoneIds, @Nullable List<String> milestones,
            @Nullable String suite, @Nullable List<@Nullable TestInput> tests,
            TestResultsCommand.@Nullable UploadInput upload, @Nullable String ingestId, @Nullable String sourceRef,
            String reason) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, suite, tests, upload, ingestId,
                sourceRef, reason, null);
    }

    /** The same call with the tests read from the file of {@code ingestId}. */
    TestSyncCommand withFile(FileTests read) {
        return new TestSyncCommand(operationKey, projectId, milestoneId, milestone, milestoneIds, milestones, suite, tests,
                upload, ingestId, sourceRef, reason, read);
    }

    /** One test method: its name, the kind its class declares, and the numbers of the cases it checks (none is allowed). */
    public record TestInput(@Nullable String name, @Nullable String caseKind, @Nullable List<@Nullable String> caseIds,
            @Nullable String framework, @Nullable String path, @Nullable Boolean disabled) {
    }

    /**
     * The suite and the tests of a manifest file. {@code answeredDigest} is of a call that is answered already and whose file is
     * not read: it has no suite and no tests, only the digest of the tests that the answer was given for.
     */
    record FileTests(String suite, List<TestInput> tests, @Nullable String answeredDigest) {

        FileTests {
            tests = List.copyOf(tests);
        }

        static FileTests answered(String digest) {
            return new FileTests("", List.of(), digest);
        }
    }
}
