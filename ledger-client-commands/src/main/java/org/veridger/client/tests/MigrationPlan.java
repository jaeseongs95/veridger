// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.client.tests.SourceEdits.ByteEdit;
import org.veridger.commandline.migration.MigrationFiles;
import org.veridger.commandline.migration.MigrationFiles.StepFile;
import org.veridger.commandline.migration.MigrationFiles.StoredCase;

/**
 * The plan of {@code tests-migrate}, which {@code plan} writes and {@code apply} carries out: the third of the files that the steps hand
 * to each other ({@link MigrationFiles}). It stays on the computer of the sources.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class MigrationPlan {

    /** What {@code apply} changes, with the report on which it was decided. */
    record Plan(Report report, List<FileChange> files) implements StepFile {

        static final String FILE_FORMAT = "veridger-migrate-plan";

        /** @throws IllegalArgumentException when the file holds something else */
        @JsonCreator
        static Plan read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("report") @Nullable Report report, @JsonProperty("files") @Nullable List<@Nullable FileChange> files) {
            MigrationFiles.requireFormat(FILE_FORMAT, format, version);
            if (report == null) {
                throw new IllegalArgumentException("report is missing");
            }
            MigrationFiles.required(report.undecidedKinds, "undecided_kinds");
            return new Plan(report, MigrationFiles.required(files, "files"));
        }

        @Override
        public String format() {
            return FILE_FORMAT;
        }
    }

    /**
     * The change of one file.
     *
     * @param path   its path below the project root
     * @param before the SHA-256 of the file that the edits belong to
     * @param after  the SHA-256 of the file once they are made
     */
    record FileChange(String path, String before, String after, List<ByteEdit> edits) {

        @JsonCreator
        static FileChange read(@JsonProperty("path") @Nullable String path, @JsonProperty("before") @Nullable String before,
                @JsonProperty("after") @Nullable String after, @JsonProperty("edits") @Nullable List<@Nullable ByteEdit> edits) {
            return new FileChange(MigrationFiles.required(path, "the path of a file"), MigrationFiles.required(before, "the before of " + path),
                    MigrationFiles.required(after, "the after of " + path), MigrationFiles.required(edits, "the edits of " + path));
        }
    }

    /**
     * What the plan found. The lists of pairs are null when no test cases were given.
     *
     * @param tests                  how many tests the sources have
     * @param numbered               how many of them have numbers already
     * @param paired                 how many of the others have a test case for sure
     * @param oldMarkersLeft         how many tests keep the marker of Veridger 17 after {@code apply}
     * @param undecidedKinds         the classes, modules and files whose kind cannot be told
     * @param unreadableTests        the tests that cannot be paired or changed, with the reason
     * @param testsWithoutCase       the tests that no test case belongs to
     * @param testsWithSeveralCases  the tests that several test cases may belong to
     * @param casesWithoutTest       the test cases that no test belongs to
     * @param casesWithSeveralTests  the test cases that several tests claim
     * @param otherKinds             the pairs whose number has another kind than the class of the test
     * @param outerMarkersLeft       the classes and suites that keep an old marker, since tests in them have no number yet
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Report(int tests, int numbered, @Nullable Integer paired, @JsonProperty("old_markers_left") int oldMarkersLeft,
            @JsonProperty("undecided_kinds") List<Unclear> undecidedKinds,
            @JsonProperty("unreadable_tests") List<Unclear> unreadableTests,
            @JsonProperty("tests_without_case") @Nullable List<UnpairedTest> testsWithoutCase,
            @JsonProperty("tests_with_several_cases") @Nullable List<TestCases> testsWithSeveralCases,
            @JsonProperty("cases_without_test") @Nullable List<StoredCase> casesWithoutTest,
            @JsonProperty("cases_with_several_tests") @Nullable List<CaseTests> casesWithSeveralTests,
            @JsonProperty("other_kinds") @Nullable List<OtherKind> otherKinds,
            @JsonProperty("outer_markers_left") List<String> outerMarkersLeft) {
    }

    /** Something that stays as it is, and why. */
    record Unclear(String name, String path, String reason) {
    }

    /** A test and the names that Veridger 17 may have stored for it. */
    record UnpairedTest(String test, String path, @JsonProperty("test_refs") List<String> testRefs) {
    }

    record TestCases(String test, String path, @JsonProperty("case_ids") List<String> caseIds) {
    }

    record CaseTests(@JsonProperty("case_id") String caseId, List<String> tests) {
    }

    /** A pair whose number has another kind than {@code kind}, the one of the class of the test. */
    record OtherKind(@JsonProperty("case_id") String caseId, String kind, String test, String path) {
    }
}
