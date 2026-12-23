// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

/**
 * One common code of the seed, in the form it has in the ledger ({@code common_code}): the key is the group and the code,
 * the state is the name of the state ({@code ACTIVE} for every code of the seed). An absent name or description is the empty text.
 */
public record SeedCode(String group, String code, String nameKo, String nameEn, String descriptionKo, String descriptionEn,
        int sortOrder, String state) {
}
