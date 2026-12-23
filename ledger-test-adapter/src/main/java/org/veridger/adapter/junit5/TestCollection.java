// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The tests of a manifest by name, with every problem of what they declare. A problem does not stop the collection: all of
 * them are told at once, and then nothing is written. The listener, the discovery, the merger and the static scan of
 * {@code ledger-cli} collect their tests here, so all of them judge the same tests alike.
 */
public final class TestCollection {

    private final int maxTests;
    private final Map<String, TestEntry> tests = new LinkedHashMap<>();
    /** The name of the test that has a number. */
    private final Map<String, String> testOfCase = new HashMap<>();
    /** Each problem, and whether it is one of a kind alone, which says nothing against the results. */
    private final Map<String, Boolean> problems = new LinkedHashMap<>();

    public TestCollection() {
        this(ManifestFormat.MAX_TESTS);
    }

    public TestCollection(int maxTests) {
        this.maxTests = maxTests;
    }

    /** The tests in the order they came first. */
    public List<TestEntry> tests() {
        return List.copyOf(tests.values());
    }

    /** The test of this name as it is known by now, or null. */
    @Nullable TestEntry find(String name) {
        return tests.get(name);
    }

    /** Adds something that keeps every file from being written. */
    public void addProblem(String text) {
        problems.put(text, false);
    }

    /** Adds a problem of a kind, which keeps the manifest from being written, but not the results of a run without one. */
    public void addKindProblem(String text) {
        problems.putIfAbsent(text, true);
    }

    /** Adds the problem of a class that runs tests and states no kind. */
    public void addMissingKind(String className) {
        addKindProblem(className + ": the kind of its tests is missing: put @VeridgerKind(\"UNIT\") on the class, with the code "
                + "of their kind");
    }

    /** Adds the problem of a nested class that states another kind than the outermost class. */
    public void addChangedKind(String nestedName, String nestedKind, String topName, String kind) {
        addKindProblem(nestedName + " states the kind " + nestedKind + ", but it is a part of " + topName + ", which has the kind "
                + kind + ": a class has one kind, so put the tests of another kind in a class of their own");
    }

    /**
     * Adds a test, or one more run of a test that is known, and answers the test as it is kept.
     *
     * @throws IllegalStateException when the test is new and the collection holds the most tests already, or when its tests link
     *                               more numbers in all than one manifest may
     */
    public TestEntry add(TestEntry found) {
        TestEntry known = tests.get(found.name());
        checkNumbersAgainstKind(found);
        if (known == null) {
            if (tests.size() >= maxTests) {
                throw new IllegalStateException("test count exceeds limit " + maxTests);
            }
            tests.put(found.name(), found);
            claimNumbers(found);
            return found;
        }
        if (!known.caseIds().equals(found.caseIds())) {
            addProblem("two tests with different test case numbers have the name " + found.name()
                    + ": give them different names");
        }
        if (known.caseKind() != null && found.caseKind() != null && !known.caseKind().equals(found.caseKind())) {
            addKindProblem(found.name() + " runs in classes of different kinds, " + known.caseKind() + " and " + found.caseKind()
                    + ": a test has one kind");
        }
        TestEntry joined = known.joinedWith(found);
        tests.put(joined.name(), joined);
        return joined;
    }

    private void claimNumbers(TestEntry test) {
        for (String caseId : test.caseIds()) {
            String other = testOfCase.putIfAbsent(caseId, test.name());
            if (other != null) {
                addProblem("the number " + caseId + " is on two tests, and a test case belongs to one: " + other + " and "
                        + test.name());
            }
        }
        if (testOfCase.size() > ManifestFormat.MAX_TESTS) {
            throw new IllegalStateException("the tests have more than " + ManifestFormat.MAX_TESTS + " test case numbers in all");
        }
    }

    private void checkNumbersAgainstKind(TestEntry test) {
        String kind = test.caseKind();
        if (kind == null) {
            return;
        }
        for (String caseId : test.caseIds()) {
            String kindOfNumber = ManifestFormat.kindOfCaseId(caseId);
            if (!Objects.equals(kindOfNumber, kind)) {
                addKindProblem(test.name() + ": the number " + caseId + " is of the kind " + kindOfNumber
                        + ", but the test is of the kind " + kind);
            }
        }
    }

    /** Every problem found; {@code withKinds} counts the ones of kinds alone too. */
    public List<String> problems(boolean withKinds) {
        return problems.entrySet().stream().filter(problem -> withKinds || !problem.getValue()).map(Map.Entry::getKey).toList();
    }

    /**
     * Refuses to go on when there is a problem.
     *
     * @throws IllegalStateException with every problem found; {@code withKinds} counts the ones of kinds alone too
     */
    void requireNoProblems(boolean withKinds) {
        List<String> found = problems(withKinds);
        if (!found.isEmpty()) {
            throw new IllegalStateException("nothing was written, because of what the tests declare:\n- "
                    + String.join("\n- ", found));
        }
    }
}
