// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.migration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.ManifestFormat;

/**
 * The files that the steps of {@code tests-migrate} hand to each other, each one JSON object with its {@code format} and
 * {@code format_version}. They may go from the computer of the server to the one of the sources and back, and hold no secret.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MigrationFiles {

    public static final int VERSION = 1;

    /** One file; {@code format} names what it holds. */
    public interface StepFile {
        String format();
    }

    public static void requireFormat(String expected, @Nullable String format, int version) {
        if (!Objects.equals(format, expected) || version != VERSION) {
            throw new IllegalArgumentException("its format is not " + expected + " " + VERSION);
        }
    }

    public static <T> List<T> required(@Nullable List<@Nullable T> list, String name) {
        List<T> found = list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
        if (list == null || found.size() < list.size()) {
            throw new IllegalArgumentException(name + " is missing or holds nothing");
        }
        return found;
    }

    public static String required(@Nullable String text, String name) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(name + " is missing");
        }
        return text;
    }

    /** The test cases of a project with the names that Veridger 17 stored for their tests. */
    public record Cases(@JsonProperty("project_id") String projectId, List<StoredCase> cases) implements StepFile {

        public static final String FILE_FORMAT = "veridger-migrate-cases";

        /** @throws IllegalArgumentException when the file holds something else, or one number or one name twice */
        @JsonCreator
        static Cases read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("project_id") @Nullable String projectId,
                @JsonProperty("cases") @Nullable List<@Nullable StoredCase> cases) {
            requireFormat(FILE_FORMAT, format, version);
            Cases read = new Cases(required(projectId, "project_id"), required(cases, "cases"));
            Set<String> seen = new HashSet<>();
            for (StoredCase stored : read.cases) {
                if (!seen.add(stored.caseId) || !seen.add(stored.testRef)) {
                    throw new IllegalArgumentException("the number or the test_ref of " + stored.caseId + " is in it twice");
                }
            }
            return read;
        }

        @Override
        public String format() {
            return FILE_FORMAT;
        }
    }

    /** One test case and the name of its test; the kind of the test case is a part of its number. */
    public record StoredCase(@JsonProperty("case_id") String caseId, @JsonProperty("test_ref") String testRef) {

        @JsonCreator
        static StoredCase read(@JsonProperty("case_id") @Nullable String caseId,
                @JsonProperty("test_ref") @Nullable String testRef) {
            String number = ManifestFormat.checkCaseIds(List.of(required(caseId, "a case_id"))).getFirst();
            return new StoredCase(number, required(testRef, "the test_ref of " + number));
        }
    }

    /** The test cases that need a number of another kind, for the server. */
    public record Renumber(@JsonProperty("project_id") String projectId, List<NewKind> cases) implements StepFile {

        public static final String FILE_FORMAT = "veridger-migrate-renumber";

        /** @throws IllegalArgumentException when the file holds something else */
        @JsonCreator
        static Renumber read(@JsonProperty("format") @Nullable String format, @JsonProperty("format_version") int version,
                @JsonProperty("project_id") @Nullable String projectId,
                @JsonProperty("cases") @Nullable List<@Nullable NewKind> cases) {
            requireFormat(FILE_FORMAT, format, version);
            return new Renumber(required(projectId, "project_id"), required(cases, "cases"));
        }

        @Override
        public String format() {
            return FILE_FORMAT;
        }
    }

    /** A test case and the kind that its number has to have. */
    public record NewKind(@JsonProperty("case_id") String caseId, String kind) {

        @JsonCreator
        static NewKind read(@JsonProperty("case_id") @Nullable String caseId, @JsonProperty("kind") @Nullable String kind) {
            String number = required(caseId, "a case_id");
            return new NewKind(number, required(kind, "the kind of " + number));
        }
    }
}
