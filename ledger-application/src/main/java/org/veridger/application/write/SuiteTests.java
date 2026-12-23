// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.tests.ingest.TestNames;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.write.WriteResult.TestSyncResult.UnnumberedTest;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;

/**
 * The tests of one suite as a sync gives them, checked as far as they can be without the ledger: every name stands once, every
 * number has its form, stands on one test and has the kind that the class of the test declares.
 */
record SuiteTests(String suite, List<SuiteTest> tests) {

    /** The field of a sync that holds its tests, the start of the path of every refusal of one. */
    static final String FIELD = "tests";

    /** How many tests or cases a refusal or an answer names; the others are counted. */
    static final int SHOWN = 20;

    /** One test method as checked. */
    record SuiteTest(String name, String kind, List<String> caseIds, @Nullable String framework, @Nullable String path,
            boolean disabled) {
    }

    /** Checks the tests of a call; {@code max} is how many there may be. */
    static SuiteTests of(@Nullable String suite, @Nullable List<TestSyncCommand.@Nullable TestInput> input, int max) {
        if (suite == null || suite.isBlank()) {
            throw ValidationException.invalid("suite", ValidationReason.REQUIRED);
        }
        if (TestNames.isInvalidLabel(suite)) {
            throw ValidationException.invalid("suite", ValidationReason.MUST_MATCH, TestNames.LABEL_FORMAT);
        }
        if (input == null || input.isEmpty() || input.size() > max) {
            throw ValidationException.invalid(FIELD, ValidationReason.MUST_HOLD_ITEMS, "1", Integer.toString(max));
        }
        List<SuiteTest> tests = new ArrayList<>(input.size());
        Set<String> names = new HashSet<>();
        Map<String, String> nameByNumber = new LinkedHashMap<>();
        for (int i = 0; i < input.size(); i++) {
            String path = FIELD + "[" + i + "]";
            SuiteTest test = test(path, input.get(i));
            if (!names.add(test.name())) {
                throw ValidationException.invalid(path + ".name", ValidationReason.TEST_KEY_TWICE, test.name());
            }
            for (String caseId : test.caseIds()) {
                String other = nameByNumber.putIfAbsent(caseId, test.name());
                if (other != null) {
                    throw onTwoTests(path + ".case_ids", caseId, other, test.name(), suite);
                }
            }
            tests.add(test);
        }
        return new SuiteTests(suite, List.copyOf(tests));
    }

    private static SuiteTest test(String path, TestSyncCommand.@Nullable TestInput input) {
        if (input == null) {
            throw ValidationException.invalid(path, ValidationReason.REQUIRED);
        }
        if (input.name() == null || input.name().isBlank()) {
            throw ValidationException.invalid(path + ".name", ValidationReason.REQUIRED);
        }
        String kind = input.caseKind();
        if (kind == null) {
            throw ValidationException.invalid(path + ".case_kind", ValidationReason.REQUIRED);
        }
        if (!TestCaseText.KIND_CODE_PATTERN.matcher(kind).matches()) {
            throw ValidationException.invalid(path + ".case_kind", ValidationReason.TEST_CASE_KIND_FORMAT);
        }
        return new SuiteTest(TestNames.clean(input.name()), kind,
                caseIds(path + ".case_ids", kind, input.caseIds() == null ? List.of() : input.caseIds()),
                TestCaseText.optionalSingleLine(TestCaseKey.withoutLedgerIds(input.framework()), path + ".framework",
                        TestCaseText.MAX_FRAMEWORK),
                TestCaseText.optionalSingleLine(TestCaseKey.withoutLedgerIds(input.path()), path + ".path",
                        TestCaseText.MAX_PATH),
                Boolean.TRUE.equals(input.disabled()));
    }

    private static List<String> caseIds(String path, String kind, List<@Nullable String> input) {
        if (input.size() > TestNdjsonReader.MAX_CASE_IDS) {
            throw ValidationException.invalid(path, ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestNdjsonReader.MAX_CASE_IDS));
        }
        List<String> out = new ArrayList<>(input.size());
        for (String raw : input) {
            if (!TestCaseId.isValid(raw)) {
                throw ValidationException.invalid(path, ValidationReason.TEST_ID_FORMAT, TestCaseId.FORM);
            }
            TestCaseId id = TestCaseId.of(raw);
            if (out.contains(id.value())) {
                throw ValidationException.invalid(path, ValidationReason.LISTED_TWICE, id.value());
            }
            if (!Objects.equals(id.kindCode(), kind)) {
                throw ValidationException.invalid(path, ValidationReason.TEST_KIND_DIFFERS, id.value(), id.kindCode(), kind);
            }
            out.add(id.value());
        }
        return List.copyOf(out);
    }

    /** The refusal of a number that two tests carry; {@code heldSuite} is the suite of {@code held}. */
    static ValidationException onTwoTests(String path, String caseId, String wanted, String held, String heldSuite) {
        return ValidationException.invalid(path, ValidationReason.TEST_NUMBER_ON_TWO_TESTS, caseId, wanted, held, heldSuite);
    }

    /** The link of each case number, in the order of the tests. */
    Map<String, LinkedTest> links() {
        Map<String, LinkedTest> out = new LinkedHashMap<>();
        for (SuiteTest test : tests) {
            for (String caseId : test.caseIds()) {
                out.put(caseId, new LinkedTest(caseId, suite, test.name(), test.framework(), test.path(), test.disabled()));
            }
        }
        return out;
    }

    /** The tests without a case number. */
    List<UnnumberedTest> unnumbered() {
        return tests.stream().filter(test -> test.caseIds().isEmpty())
                .map(test -> new UnnumberedTest(test.name(), test.kind())).toList();
    }

    /** Refuses the sync with the first {@value #SHOWN} of {@code texts} and the count of the others. */
    static ValidationException refused(ValidationReason reason, Collection<String> texts) {
        return ValidationException.invalid(FIELD, reason, String.join(", ", texts.stream().limit(SHOWN).toList()),
                Integer.toString(Math.max(0, texts.size() - SHOWN)));
    }

    /** The digest of the suite and its tests, independent of their order and of the order of the numbers of a test. */
    String digest() {
        StringBuilder text = new StringBuilder();
        TestResultRows.appendField(text, suite);
        TestResultRows.appendField(text, Integer.toString(tests.size()));
        tests.stream().sorted(Comparator.comparing(SuiteTest::name)).forEach(test -> {
            TestResultRows.appendField(text, test.name());
            TestResultRows.appendField(text, test.kind());
            TestResultRows.appendField(text, TestSyncOperation.encodeList(test.caseIds().stream().sorted().toList()));
            TestResultRows.appendField(text, test.framework());
            TestResultRows.appendField(text, test.path());
            TestResultRows.appendField(text, test.disabled() ? "1" : "0");
        });
        return TestResultRows.digest(text);
    }
}
