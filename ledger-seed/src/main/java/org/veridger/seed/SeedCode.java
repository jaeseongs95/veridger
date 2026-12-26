// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;

/**
 * One common code of the seed, in the form it has in the ledger ({@code common_code}): the key is the group and the code. Every
 * code of the seed is {@link CodeState#ACTIVE}. An absent name or description is the empty text.
 */
public record SeedCode(CodeGroup group, String code, String nameKo, String nameEn, String descriptionKo, String descriptionEn,
        int sortOrder, CodeState state) {
}
