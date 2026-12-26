// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What one source file of Veridger 17 says of its tests, and the places where their kinds and numbers belong now. Java files are
 * read by {@link JavaMigrationReader}, the others by the scripts of their languages (adapters/js/veridger-js-migrate.js and
 * adapters/pytest/veridger_migrate.py), which write this record as JSON. {@link MigrationPlanner} decides which edits are made.
 *
 * @param path         the path below the project root
 * @param imports      how the names that the edits use come into the file; null in a file without tests
 * @param holders      the classes, modules and files that state the kind of tests
 * @param tests        the tests that the file declares
 * @param outerMarkers the old markers around tests: on a class or a describe, where no number belongs
 */
record MigrationSource(String path, @Nullable Imports imports, List<Holder> holders, List<OldTest> tests,
        List<OuterMarker> outerMarkers) {

    /** What stands for the kind in the text of an {@link Edit}. */
    static final String KIND = "$KIND";
    /** What stands for the number in the text of an {@link Edit}. */
    static final String CASE = "$CASE";

    /** Puts {@code text} in the place of the source from {@code start} to before {@code end}, without a byte order mark. */
    record Edit(int start, int end, String text) {
    }

    /**
     * The text that imports the names not imported yet, at one place of the file.
     *
     * @param caseName the name for a number, or null when the file has it
     * @param kindName the name for a kind, or null when the file has it
     * @param refusal  why nothing can be imported, or null
     */
    record Imports(int at, String before, String separator, String after, @Nullable String caseName, @Nullable String kindName,
            @Nullable String refusal) {
    }

    /**
     * What states the kind of tests.
     *
     * @param key     the path of its file, {@code #} and its name
     * @param kind    the kind that it states already, or null
     * @param edits   what states the kind
     * @param refusal why no kind can be stated here, or null
     */
    record Holder(String key, String name, @Nullable String kind, List<Edit> edits, @Nullable String refusal) {
    }

    /**
     * A test.
     *
     * @param holders     the keys of the holders that it has its kind from; several for a test that several classes inherit
     * @param refs        the names that Veridger 17 may have stored for it
     * @param declaredRef whether the source gives the name itself
     * @param kind        the kind that the source declares on it or around it, or null
     * @param caseIds     the numbers that it has already
     * @param marked      whether an old marker is on it
     * @param edits       what gives it a number
     * @param refusal     why it cannot be given one, or null
     */
    record OldTest(String name, List<String> holders, List<String> refs, boolean declaredRef, @Nullable String kind,
            List<String> caseIds, boolean marked, List<Edit> edits, @Nullable String refusal) {
    }

    /** An old marker around tests, the edits that take it off, and the places of those tests in {@link #tests}. */
    record OuterMarker(String name, List<Edit> edits, List<Integer> tests) {
    }
}
