// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.TextRule;

/**
 * The ten attribute values of a common code ({@code atrb01}–{@code atrb10}): values that describe the code itself. A slot
 * without a value is {@code null}; a blank value is stored as {@code null}, a value is at most 200 characters.
 */
public record CodeAttributes(List<@Nullable String> values) {

    /** A code without attributes. */
    public static final CodeAttributes NONE = new CodeAttributes(Collections.nCopies(CodeAttributeSlot.SLOTS, null));

    public CodeAttributes(@Nullable List<@Nullable String> values) {
        if (values == null || values.size() != CodeAttributeSlot.SLOTS) {
            throw new IllegalArgumentException("a code has " + CodeAttributeSlot.SLOTS + " attribute slots");
        }
        List<@Nullable String> normalized = new ArrayList<>(CodeAttributeSlot.SLOTS);
        for (int i = 0; i < CodeAttributeSlot.SLOTS; i++) {
            normalized.add(normalize(i + 1, values.get(i)));
        }
        this.values = Collections.unmodifiableList(normalized);
    }

    /** Attributes from the values of the slots in order; fewer than ten leave the rest empty. */
    public static CodeAttributes of(@Nullable String... values) {
        @Nullable String[] all = Arrays.copyOf(values, CodeAttributeSlot.SLOTS);
        return new CodeAttributes(Arrays.asList(all));
    }

    private static @Nullable String normalize(int slot, @Nullable String value) {
        try {
            return TextRule.CODE_ATTRIBUTE.optional(value);
        } catch (ValidationException tooLong) {
            throw ValidationException.invalid(CodeAttributeSlot.column(slot), ValidationReason.MUST_BE_AT_MOST_CHARS,
                    tooLong, String.valueOf(TextRule.CODE_ATTRIBUTE.max()));
        }
    }

    /** The value of a slot (1 to 10), or {@code null}. */
    public @Nullable String get(int slot) {
        return values.get(slot - 1);
    }

    /** These attributes with one slot set to {@code value} ({@code null} or blank clears it). */
    public CodeAttributes with(int slot, @Nullable String value) {
        List<@Nullable String> next = new ArrayList<>(values);
        next.set(slot - 1, value);
        return new CodeAttributes(next);
    }

    /** The slots that have a value, by column name ({@code atrb01} ...), in slot order. */
    public Map<String, String> present() {
        Map<String, String> present = new LinkedHashMap<>();
        for (int i = 0; i < CodeAttributeSlot.SLOTS; i++) {
            String value = values.get(i);
            if (value != null) {
                present.put(CodeAttributeSlot.column(i + 1), value);
            }
        }
        return Collections.unmodifiableMap(present);
    }

    /**
     * Checks the slots that the group declares and returns the attributes as stored (a flag in upper case, a number without
     * leading zeros); a slot that the group does not declare is kept as given.
     *
     * @throws ValidationException VALIDATION_FAILED on {@code atrbNN} when a declared value has the wrong format, or a required
     *         slot has none
     */
    public CodeAttributes checkedFor(CodeGroup group) {
        List<@Nullable String> checked = new ArrayList<>(values);
        for (CodeAttributeSlot slot : group.attributeSlots()) {
            String value = values.get(slot.slot() - 1);
            if (value == null) {
                if (slot.required()) {
                    throw ValidationException.invalid(slot.column(), ValidationReason.REQUIRED);
                }
                continue;
            }
            checked.set(slot.slot() - 1, slot.format().normalize(slot.column(), value));
        }
        return new CodeAttributes(checked);
    }

    /** The names of the slots whose value differs from {@code other}, in slot order, for the audit trail. */
    public List<String> changedFrom(CodeAttributes other) {
        List<String> changed = new ArrayList<>();
        for (int i = 0; i < CodeAttributeSlot.SLOTS; i++) {
            if (!java.util.Objects.equals(values.get(i), other.values.get(i))) {
                changed.add(CodeAttributeSlot.column(i + 1));
            }
        }
        return changed;
    }
}
