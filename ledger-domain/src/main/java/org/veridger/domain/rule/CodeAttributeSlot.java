// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Objects;

/**
 * The meaning that a code group gives to one attribute column of its codes ({@code atrb01} .. {@code atrb10}): the slot number
 * (1 to 10), the names in Korean and English, the format of the value and whether every code of the group must have one. A slot
 * that the group does not declare takes any text of at most 200 characters and no program reads it.
 */
public record CodeAttributeSlot(int slot, String nameKo, String nameEn, AttributeFormat format, boolean required) {

    /** The number of attribute columns of a common code. */
    public static final int SLOTS = 10;

    public CodeAttributeSlot {
        if (slot < 1 || slot > SLOTS) {
            throw new IllegalArgumentException("slot out of range: " + slot);
        }
        Objects.requireNonNull(nameKo, "nameKo");
        Objects.requireNonNull(nameEn, "nameEn");
        Objects.requireNonNull(format, "format");
        if (format == AttributeFormat.CODE) {
            throw new IllegalArgumentException("a code attribute holds no code of another group");
        }
    }

    /** The column (and wire) name of a slot: {@code atrb01} .. {@code atrb10}. */
    public static String column(int slot) {
        return String.format(java.util.Locale.ROOT, "atrb%02d", slot);
    }

    /** The column name of this slot. */
    public String column() {
        return column(slot);
    }
}
