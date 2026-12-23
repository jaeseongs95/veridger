// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.ManifestFormat;
import org.veridger.cli.tests.SourceEdits.ByteEdit;

/**
 * The files that the steps of {@code tests-migrate} hand to each other, each one JSON object with its {@code format} and
 * {@code format_version}. They may go from the computer of the server to the one of the sources and back, and hold no secret.
 */
final class MigrationFiles {

    private static final int VERSION = 1;

    private MigrationFiles() {
    }

    private static void requireFormat(String expected, @Nullable String format, int version) {
        if (!Objects.equals(format, expected) || version != VERSION) {
            throw new IllegalArgumentException("its format is not " + expected + " " + VERSION);
        }
    }

    private static <T> List<T> required(@Nullable List<@Nullable T> list, String name) {
        List<T> found = list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
        if (list == null || found.size() < list.size()) {
            throw new IllegalArgumentException(name + " is missing or holds nothing");
        }
        return found;
    }

    private static String required(@Nullable String text, String name) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(name + " is missing");
        }
        return text;
    }

    /** The test cases of a project with the names that Veridger 17 stored for their tests. */
    record Cases(String format, @JsonProperty("format_version") int formatVersion, @JsonProperty("project_id") String projectId,
            List<StoredCase> cases) {

        static final String FILE_FORMAT = "veridger-migrate-cases";

        /** @throws IllegalArgumentException when the file holds something else, or one number or one name twice */
        @JsonCreator
        static Cases read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("project_id") @Nullable String projectId,
                @JsonProperty("cases") @Nullable List<@Nullable StoredCase> cases) {
            requireFormat(FILE_FORMAT, format, version);
            Cases read = of(required(projectId, "project_id"), required(cases, "cases"));
            Set<String> seen = new HashSet<>();
            for (StoredCase stored : read.cases) {
                if (!seen.add(stored.caseId) || !seen.add(stored.testRef)) {
                    throw new IllegalArgumentException("the number or the test_ref of " + stored.caseId + " is in it twice");
                }
            }
            return read;
        }

        static Cases of(String projectId, List<StoredCase> cases) {
            return new Cases(FILE_FORMAT, VERSION, projectId, cases);
        }
    }

    /** One test case and the name of its test; the kind of the test case is a part of its number. */
    record StoredCase(@JsonProperty("case_id") String caseId, @JsonProperty("test_ref") String testRef) {

        @JsonCreator
        static StoredCase read(@JsonProperty("case_id") @Nullable String caseId,
                @JsonProperty("test_ref") @Nullable String testRef) {
            String number = ManifestFormat.checkCaseIds(List.of(required(caseId, "a case_id"))).getFirst();
            return new StoredCase(number, required(testRef, "the test_ref of " + number));
        }
    }

    /** The test cases that need a number of another kind, for the server. */
    record Renumber(String format, @JsonProperty("format_version") int formatVersion, @JsonProperty("project_id") String projectId,
            List<NewKind> cases) {

        static final String FILE_FORMAT = "veridger-migrate-renumber";

        /** @throws IllegalArgumentException when the file holds something else */
        @JsonCreator
        static Renumber read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("project_id") @Nullable String projectId,
                @JsonProperty("cases") @Nullable List<@Nullable NewKind> cases) {
            requireFormat(FILE_FORMAT, format, version);
            return of(required(projectId, "project_id"), required(cases, "cases"));
        }

        static Renumber of(String projectId, List<NewKind> cases) {
            return new Renumber(FILE_FORMAT, VERSION, projectId, cases);
        }
    }

    /** A test case and the kind that its number has to have. */
    record NewKind(@JsonProperty("case_id") String caseId, String kind) {

        @JsonCreator
        static NewKind read(@JsonProperty("case_id") @Nullable String caseId, @JsonProperty("kind") @Nullable String kind) {
            String number = required(caseId, "a case_id");
            return new NewKind(number, required(kind, "the kind of " + number));
        }
    }

    /** What {@code apply} changes, with the report on which it was decided. */
    record Plan(String format, @JsonProperty("format_version") int formatVersion, Report report, List<FileChange> files) {

        static final String FILE_FORMAT = "veridger-migrate-plan";

        /** @throws IllegalArgumentException when the file holds something else */
        @JsonCreator
        static Plan read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("report") @Nullable Report report, @JsonProperty("files") @Nullable List<@Nullable FileChange> files) {
            requireFormat(FILE_FORMAT, format, version);
            if (report == null) {
                throw new IllegalArgumentException("report is missing");
            }
            required(report.undecidedKinds, "undecided_kinds");
            return of(report, required(files, "files"));
        }

        static Plan of(Report report, List<FileChange> files) {
            return new Plan(FILE_FORMAT, VERSION, report, files);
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
            return new FileChange(required(path, "the path of a file"), required(before, "the before of " + path),
                    required(after, "the after of " + path), required(edits, "the edits of " + path));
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
