// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.validation.Between;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * The definition of a project attribute ({@code project_attr_def}): a property that every project may have, shown on the create
 * and edit screens of a project. Attributes are added as data, not as columns of {@code project}, so a new one needs no change of
 * the program. A system attribute ({@link #KIND}, {@link #TEST_CASES}, {@link #TEST_GATE}) is read by the program: it cannot be
 * removed and its type, code group and number of values never change; only its names, order and state of display may.
 *
 * <p>A {@link AttributeFormat#CODE} attribute takes codes of one common code group, several when {@code multi} (at most
 * {@code maxCount}), one of them marked main when {@code main}. The four flags are stored as 0 or 1. Any other type takes one value. {@code defaultValue} is the value
 * of a project that has none stored. {@code showWhen} names a FLAG attribute: the screens show this one only while that flag is on.
 */
public record ProjectAttrDef(String name, String nameKo, String nameEn, AttributeFormat type,
        @Nullable CodeGroup codeGroup, @Between(min = 0, max = 1) int multiUse, @Between(min = 0, max = 1) int mainUse,
        @Between(min = 0, max = 1) int requiredFlag, @Between(min = 0, max = 1) int systemFlag,
        @Positive int maxCount, @Nullable String defaultValue,
        @Nullable String showWhen, int sortOrder, CodeState state, long version, ActorId createdBy,
        @Nullable Instant createdAt) implements SelfConsistent {

    /** The kinds of the project, codes of {@link CodeGroup#PROJECT_KIND}, several, one of them main. */
    public static final String KIND = "kind";
    /** Whether the project manages test cases ({@code Y}/{@code N}, off unless set). */
    public static final String TEST_CASES = "test_cases";
    /** Whether the test gate blocks completions and milestone closes of a project with test cases ({@code Y} unless set). */
    public static final String TEST_GATE = "test_gate";
    /** Whether CI test runs count toward test gate satisfaction ({@code N} unless set). */
    public static final String TEST_CI_GATE = "test_ci_gate";
    /**
     * Whether completions and milestone closes need every record checked by its test cases, or waived ({@code N} unless set).
     */
    public static final String COVERAGE_GATE = "coverage_gate";
    /** Whether a sync that holds a test without a case number is refused ({@code N} unless set). */
    public static final String TEST_CASE_ID_REQUIRED = "test_case_id_required";
    /** The least percentage of lines that the tests of a milestone should run, 1 to 100 (none unless set). */
    public static final String COVERAGE_LINE_MIN = "coverage_line_min";
    /** The least percentage of branches that the tests of a milestone should run, 1 to 100 (none unless set). */
    public static final String COVERAGE_BRANCH_MIN = "coverage_branch_min";
    /** Work-rule enforcement mode of the project ({@code NONE}, {@code ACK}, {@code CHECK}; default {@code NONE}). */
    public static final String RULES_ENFORCE = "rules_enforce";

    private static final Pattern NAME_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,29}");

    public ProjectAttrDef(String name, @Nullable String nameKo, @Nullable String nameEn, AttributeFormat type,
            @Nullable CodeGroup codeGroup, int multiUse, int mainUse, int requiredFlag, int systemFlag, int maxCount,
            @Nullable String defaultValue, @Nullable String showWhen, int sortOrder, @Nullable CodeState state,
            long version, ActorId createdBy, @Nullable Instant createdAt) {
        String checkedAttrName = checkedName("attr_name", name);
        String checkedNameKo = TextRule.ATTRIBUTE_NAME.required("name_ko", nameKo);
        String checkedNameEn = Objects.requireNonNullElse(TextRule.ATTRIBUTE_NAME.optional("name_en", nameEn),
                checkedNameKo);
        Objects.requireNonNull(type, "type");
        String resolvedDefault = type == AttributeFormat.CODE
                ? TextRule.ATTRIBUTE_NAME.optional("default_val", defaultValue)
                : type.normalize("default_val", TextRule.ATTRIBUTE_NAME.optional("default_val", defaultValue));
        String resolvedShowWhen = VisibleText.isBlank("show_when", showWhen) ? null : checkedName("show_when", showWhen);
        if (Objects.equals(checkedAttrName, resolvedShowWhen)) {
            throw ValidationException.invalid("show_when", ValidationReason.MUST_DIFFER_FROM, "attr_name");
        }
        this.name = checkedAttrName;
        this.nameKo = checkedNameKo;
        this.nameEn = checkedNameEn;
        this.type = type;
        this.codeGroup = codeGroup;
        this.multiUse = multiUse;
        this.mainUse = mainUse;
        this.requiredFlag = requiredFlag;
        this.systemFlag = systemFlag;
        this.maxCount = multiUse == 1 ? maxCount : 1;
        this.defaultValue = resolvedDefault;
        this.showWhen = resolvedShowWhen;
        this.sortOrder = sortOrder;
        this.state = state == null ? CodeState.ACTIVE : state;
        this.version = version;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    /** A definition from its flags as booleans. */
    public static ProjectAttrDef of(String name, @Nullable String nameKo, @Nullable String nameEn, AttributeFormat type,
            @Nullable CodeGroup codeGroup, boolean multi, boolean main, boolean required, boolean system, int maxCount,
            @Nullable String defaultValue, @Nullable String showWhen, int sortOrder, @Nullable CodeState state,
            long version, ActorId createdBy, @Nullable Instant createdAt) {
        return new ProjectAttrDef(name, nameKo, nameEn, type, codeGroup, flag(multi), flag(main), flag(required),
                flag(system), maxCount, defaultValue, showWhen, sortOrder, state, version, createdBy, createdAt);
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when((type == AttributeFormat.CODE) == (codeGroup == null), "code_group", ValidationReason.EXISTS_ONLY_FOR,
                        AttributeFormat.CODE.name())
                .when(multiUse == 1 && type != AttributeFormat.CODE, "multi_use", ValidationReason.EXISTS_ONLY_FOR,
                        AttributeFormat.CODE.name())
                .when(mainUse == 1 && multiUse != 1, "main_use", ValidationReason.REQUIRED_WHEN_SET, "multi_use")
                .list();
    }

    private static int flag(boolean on) {
        return on ? 1 : 0;
    }

    /** Whether the attribute holds several codes. */
    public boolean multi() {
        return multiUse == 1;
    }

    /** Whether one of its codes is marked main. */
    public boolean marksMainCode() {
        return mainUse == 1;
    }

    /** Whether every project must have a value. */
    public boolean required() {
        return requiredFlag == 1;
    }

    /** Whether the program reads the attribute (it cannot be removed and keeps its form). */
    public boolean system() {
        return systemFlag == 1;
    }

    /** The name of an attribute as stored: a lowercase letter, then lowercase letters, digits and underscores, at most 30. */
    public static String checkedName(String field, @Nullable String name) {
        String value = VisibleText.text(field, name, false, true);
        if (value == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        if (!NAME_PATTERN.matcher(value).matches()) {
            throw ValidationException.invalid(field, ValidationReason.MUST_MATCH, NAME_PATTERN.pattern());
        }
        return value;
    }

    public boolean active() {
        return state == CodeState.ACTIVE;
    }

    /**
     * Whether {@code next} keeps everything of this definition that the program reads: the type, the code group, whether it is
     * multivalued and whether it has a main value. Only those must stay for a system attribute.
     */
    public boolean sameForm(ProjectAttrDef next) {
        return type == next.type && codeGroup == next.codeGroup && multiUse == next.multiUse && mainUse == next.mainUse
                && maxCount == next.maxCount;
    }
}
