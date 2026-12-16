// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.List;
import java.util.Optional;
import org.veridger.domain.value.Token;

/**
 * The extensible code lists. Only these exist; other value sets are fixed enums. A group may declare what some of the attribute
 * columns of its codes mean ({@link #attributeSlots()}); the program reads only those.
 */
public enum CodeGroup implements Token {
    ISSUE_CATEGORY(false),
    ISSUE_SEVERITY(true),
    DELIVERABLE_KIND(true),
    RELATION_KIND(false),
    /**
     * The kinds of project (software, publishing, research ...), the values of the project attribute {@code kind}. Its attribute
     * {@code atrb01} is the suggestion of the code for the project attribute {@code test_cases}: the create and edit screens of a
     * project tick it when a kind with {@code Y} is chosen. No gate reads it.
     */
    PROJECT_KIND(false, new CodeAttributeSlot(1, "테스트 케이스 기본 제안", "Suggest test cases", AttributeFormat.FLAG, false)),
    /** Display categories of project work rules (PROCESS, QUALITY, SECURITY, DOCS, RELEASE, COMMS, ENV). */
    WORK_RULE_KIND(false),
    /** Closed set of project work-rule enforcement modes (NONE, ACK, CHECK). */
    RULES_ENFORCEMENT(true),
    /** Uppercase test case kinds used for structured PK numbering (<PROJECT_CODE>-TC-<KIND_CODE>-<NNNN>). */
    TEST_CASE_KIND(false);

    /** The slot of {@link #PROJECT_KIND} that suggests turning test cases on. */
    public static final int TEST_CASES_SUGGESTION_SLOT = 1;

    private final boolean alwaysActive;
    private final List<CodeAttributeSlot> slots;

    CodeGroup(boolean alwaysActive, CodeAttributeSlot... slots) {
        this.alwaysActive = alwaysActive;
        this.slots = List.of(slots);
    }

    @Override
    public String token() {
        return name();
    }

    /** True when every write of a row needs an active code even if keeping an existing value. */
    public boolean alwaysActive() {
        return alwaysActive;
    }

    /** True when the group's values are a closed system set (no additions, no deactivation). */
    public boolean closed() {
        return this == RULES_ENFORCEMENT;
    }

    /** The attribute columns that this group gives a meaning to, by slot number; the others are free text. */
    public List<CodeAttributeSlot> attributeSlots() {
        return slots;
    }

    /** The declaration of one slot, when the group declares it. */
    public Optional<CodeAttributeSlot> attributeSlot(int slot) {
        return slots.stream().filter(s -> s.slot() == slot).findFirst();
    }
}
