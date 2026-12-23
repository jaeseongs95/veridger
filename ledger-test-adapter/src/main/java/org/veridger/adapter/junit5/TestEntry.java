// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One test of a manifest: a test method, however many results it gives. The texts are cleaned as every producer cleans them; the
 * separators of the path stay as they are, so a producer gives it as {@link ManifestFormat#sanitizePath} makes it.
 *
 * @param name      what a reader sees and what tells two tests apart; no test case is found by it
 * @param caseKind  the kind that its class states, or null when it states none, and then no manifest is written
 * @param caseIds   the numbers of the test cases it checks ({@link ManifestFormat#checkCaseIds}), or none
 * @param framework the test framework
 * @param path      the source file below the project root
 * @param disabled  whether the source switches the test off wherever it runs
 */
public record TestEntry(String name, @Nullable String caseKind, List<String> caseIds, @Nullable String framework,
        @Nullable String path, boolean disabled) {

    public TestEntry(String name, @Nullable String caseKind, List<String> caseIds, @Nullable String framework,
            @Nullable String path, boolean disabled) {
        this.name = ManifestFormat.displayName(name);
        this.caseKind = caseKind == null ? null : ManifestFormat.checkKind(caseKind);
        this.caseIds = List.copyOf(caseIds);
        this.framework = ManifestFormat.frameworkLabel(framework);
        this.path = ManifestFormat.pathText(path);
        this.disabled = disabled;
    }

    /**
     * This test joined with another run or another file that has it: what this one does not say comes from {@code other}, and it
     * is disabled only when both are.
     */
    TestEntry joinedWith(TestEntry other) {
        return new TestEntry(name, caseKind != null ? caseKind : other.caseKind, caseIds,
                framework != null ? framework : other.framework, path != null ? path : other.path,
                disabled && other.disabled);
    }
}
