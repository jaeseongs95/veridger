// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.workrule.RulesEnforce;

/**
 * The attributes of one project as they are in effect: the stored values of each definition, or its default value when the
 * project stores none. This is what the program reads to decide whether the project has test cases ({@link #testsEnabled()}) and
 * whether the test gate is on ({@link #testGate()}).
 */
public record ProjectAttributes(String projectId, List<ProjectAttrDef> definitions, List<ProjectAttrValue> stored) {

    public ProjectAttributes {
        definitions = List.copyOf(definitions);
        stored = List.copyOf(stored);
    }

    /** The stored values of one attribute, in stored order (the main code first). */
    public List<ProjectAttrValue> storedOf(String attr) {
        List<ProjectAttrValue> rows = new ArrayList<>();
        for (ProjectAttrValue row : stored) {
            if (Objects.equals(row.attr(), attr)) {
                rows.add(row);
            }
        }
        rows.sort((a, b) -> Boolean.compare(b.isMainCode(), a.isMainCode()));
        return Collections.unmodifiableList(rows);
    }

    /** The definition of an attribute, whatever its state. */
    public Optional<ProjectAttrDef> definition(String attr) {
        return definitions.stream().filter(d -> Objects.equals(d.name(), attr)).findFirst();
    }

    /** The value of a single-valued attribute in effect: the stored value, else the default of the definition, else none. */
    public Optional<String> value(String attr) {
        List<ProjectAttrValue> rows = storedOf(attr);
        if (!rows.isEmpty()) {
            return Optional.of(rows.getFirst().display());
        }
        return definition(attr).map(ProjectAttrDef::defaultValue);
    }

    /** Whether a flag attribute is on ({@code Y}) in effect. */
    public boolean flag(String attr) {
        return value(attr).map(AttributeFormat.YES::equals).orElse(false);
    }

    /** Whether the project manages test cases: the attribute {@code test_cases} is on. */
    public boolean testsEnabled() {
        return flag(ProjectAttrDef.TEST_CASES);
    }

    /** Whether the test gate holds completions and milestone closes: test cases are on and {@code test_gate} is on. */
    public boolean testGate() {
        return testsEnabled() && flag(ProjectAttrDef.TEST_GATE);
    }

    /**
     * Whether completions and milestone closes pass without the records checked by their test cases or waived: test cases or
     * {@code coverage_gate} is off.
     */
    public boolean coverageGateOff() {
        return !testsEnabled() || !flag(ProjectAttrDef.COVERAGE_GATE);
    }

    /** Whether CI test runs count toward test gate standings and summaries: test cases are on and {@code test_ci_gate} is on. */
    public boolean testCiGate() {
        return testsEnabled() && flag(ProjectAttrDef.TEST_CI_GATE);
    }

    /** Whether a sync that holds a test without a case number is refused: test cases and {@code test_case_id_required} are on. */
    public boolean testCaseIdRequired() {
        return testsEnabled() && flag(ProjectAttrDef.TEST_CASE_ID_REQUIRED);
    }

    /**
     * The project's work-rule enforcement mode ({@code NONE}, {@code ACK}, {@code CHECK}). Fails closed with
     * {@code VALIDATION_FAILED} if a stored value lies outside that closed set.
     */
    public RulesEnforce rulesEnforce() {
        return value(ProjectAttrDef.RULES_ENFORCE).map(RulesEnforce::parseStored).orElse(RulesEnforce.NONE);
    }

    /** The least percentage of lines that tests should run, or null when the project sets none. */
    public @Nullable Integer coverageLineMinimum() {
        return percentage(ProjectAttrDef.COVERAGE_LINE_MIN);
    }

    /** The least percentage of branches that tests should run, or null when the project sets none. */
    public @Nullable Integer coverageBranchMinimum() {
        return percentage(ProjectAttrDef.COVERAGE_BRANCH_MIN);
    }

    private @Nullable Integer percentage(String attr) {
        return testsEnabled() ? value(attr).map(Integer::valueOf).orElse(null) : null;
    }

    /** The main code of a code attribute, when it has one. */
    public Optional<String> mainCode(String attr) {
        return storedOf(attr).stream().filter(ProjectAttrValue::isMainCode).map(ProjectAttrValue::display).findFirst();
    }

    /**
     * The values in effect by attribute name, in the order of the definitions: the stored ones, or the default as one value; an
     * attribute without either is left out.
     */
    public Map<String, List<String>> effective() {
        Map<String, List<String>> values = new LinkedHashMap<>();
        for (ProjectAttrDef def : definitions) {
            List<ProjectAttrValue> rows = storedOf(def.name());
            if (!rows.isEmpty()) {
                values.put(def.name(), rows.stream().map(ProjectAttrValue::display).toList());
            } else if (def.defaultValue() != null) {
                values.put(def.name(), List.of(def.defaultValue()));
            }
        }
        return Collections.unmodifiableMap(values);
    }
}
