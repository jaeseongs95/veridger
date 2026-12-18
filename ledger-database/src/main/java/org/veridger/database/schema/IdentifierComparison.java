// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The database must compare identifiers exactly: an author id, a key or a name of the ledger tells case and accents apart
 * ({@code oauth:Abc} and {@code oauth:abc} are two authors), and the unique keys and the lookups of the repositories rely on the
 * database to do the same. A database or schema whose collation ignores case or accents is refused when it is connected
 * ({@link InfrastructureCode#DATABASE_COLLATION_INSENSITIVE}); its collation is the operator's setting of the database.
 *
 * <p>The question is asked of a real text column of the schema (the script names of {@code schema_history}), so the answer is the
 * collation the columns of the tables have, not only the one of the connection.
 */
public final class IdentifierComparison {

    private IdentifierComparison() {
    }

    /** Refuses the database when a variant of a stored script name that differs in case or accents matches a stored row. */
    public static void require(SchemaHistoryRepository history) {
        List<String> stored = history.rows().stream().map(SchemaHistoryRepository.Row::script).toList();
        if (stored.isEmpty()) {
            return;
        }
        for (String variant : variants(stored.getFirst())) {
            if (!stored.contains(variant) && history.countScripts(variant) > 0) {
                throw new InfrastructureException(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE, List.of(variant));
            }
        }
    }

    /** The name in upper case, in lower case, and with its first vowel accented: each differs from the name. */
    static List<String> variants(String name) {
        List<String> variants = new ArrayList<>();
        for (String variant : List.of(name.toUpperCase(Locale.ROOT), name.toLowerCase(Locale.ROOT), accented(name))) {
            if (!Objects.equals(variant, name) && !variants.contains(variant)) {
                variants.add(variant);
            }
        }
        return variants;
    }

    private static String accented(String name) {
        String plain = "aeiouAEIOU";
        String acute = "\u00e1\u00e9\u00ed\u00f3\u00fa\u00c1\u00c9\u00cd\u00d3\u00da";
        for (int i = 0; i < name.length(); i++) {
            int at = plain.indexOf(name.charAt(i));
            if (at >= 0) {
                return name.substring(0, i) + acute.charAt(at) + name.substring(i + 1);
            }
        }
        return name;
    }
}
