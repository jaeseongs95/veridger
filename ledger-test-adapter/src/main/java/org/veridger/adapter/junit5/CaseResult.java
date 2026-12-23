// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The result of a test for each of its test cases, with the parts it is made of: a row of a parameterized test, a repetition, a
 * dynamic test, or the run of an inheriting class.
 *
 * @param partCount how many parts there are, those that are not kept included
 * @param parts     the parts that are kept, at most {@link ManifestFormat#MAX_PARTS}: the errors first, then the failures, then
 *                  the others in the order they ran
 */
record CaseResult(RunResult total, int partCount, List<Part> parts) {

    /**
     * One result of the test; the environment and the name tell it from the others.
     *
     * @param variant the environment, or null for the one of the file, which its header names
     * @param name    null for the only result of a test in a file
     */
    record Part(@Nullable String variant, @Nullable String name, RunResult result) {

        Key key() {
            return new Key(variant, name);
        }
    }

    /** What tells the parts of a test apart. */
    record Key(@Nullable String variant, @Nullable String name) {
    }

    /** The errors, then the failures, then the rest; a stable sort keeps the order within each of them. */
    private static final Comparator<Part> FAILED_FIRST = Comparator.comparingInt((Part part) -> switch (part.result().outcome()) {
        case ERROR -> 0;
        case FAIL -> 1;
        case PASS, SKIP -> 2;
    });

    /** The result of the runs of a test; the runs of one part are one result, as nothing tells them apart. */
    static CaseResult ofRuns(List<Part> runs) {
        List<Part> parts = joinedByKey(runs).stream()
                .map(part -> new Part(part.variant(), part.name(), part.result().ofPart())).toList();
        return new CaseResult(RunResult.join(runs.stream().map(Part::result).toList()), parts.size(), kept(parts));
    }

    /** The result that a line gives which lists no parts: one part without a name. */
    static CaseResult single(@Nullable String variant, RunResult result) {
        return new CaseResult(result, 1, List.of(new Part(variant, null, result)));
    }

    /**
     * This result joined with the one of another file. A part that both files name is one part with the graver result. A part
     * that is in both files, but that one of them does not keep, cannot be recognized: it counts twice, so the number of parts
     * is then the most there can be.
     */
    CaseResult mergedWith(CaseResult other) {
        List<Part> both = new ArrayList<>(parts);
        both.addAll(other.parts);
        List<Part> joined = joinedByKey(both);
        long count = (long) partCount + other.partCount - (both.size() - joined.size());
        return new CaseResult(RunResult.join(List.of(total, other.total)), Math.clamp(count, 1, Integer.MAX_VALUE), kept(joined));
    }

    private static List<Part> joinedByKey(List<Part> runs) {
        Map<Key, List<RunResult>> byKey = new LinkedHashMap<>();
        for (Part run : runs) {
            byKey.computeIfAbsent(run.key(), _ -> new ArrayList<>()).add(run.result());
        }
        return byKey.entrySet().stream()
                .map(part -> new Part(part.getKey().variant(), part.getKey().name(), RunResult.join(part.getValue()))).toList();
    }

    private static List<Part> kept(List<Part> parts) {
        return parts.stream().sorted(FAILED_FIRST).limit(ManifestFormat.MAX_PARTS).toList();
    }
}
