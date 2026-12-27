// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The database must compare identifiers exactly: an author id, a key or a name of the ledger tells case and accents apart
 * ({@code oauth:Abc} and {@code oauth:abc} are two authors), and the unique keys and the lookups of the repositories rely on the
 * database to do the same. A database or schema whose collation ignores case or accents is refused when it is connected
 * ({@link InfrastructureCode#DATABASE_COLLATION_INSENSITIVE}); its collation is the operator's setting of the database.
 *
 * <p>Two questions are asked of the database: whether its default collation, the one a new column gets, finds a name equal to
 * that name in upper case or with an accent (asked without a table, so a new database is refused before its first file), and which
 * columns of the schema have a nondeterministic collation (the catalog of every table, not one column), so a column whose collation
 * the operator changed is refused as well.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IdentifierComparison {

    /** Refuses the database when its default collation or the collation of a column of the schema does not compare exactly. */
    public static void require(SchemaHistoryRepository history) {
        if (history.defaultCollationIsInexact()) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE,
                    List.of(ErrorPhrase.DEFAULT_COLLATION.text()));
        }
        List<String> columns = history.nondeterministicColumns();
        if (!columns.isEmpty()) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_COLLATION_INSENSITIVE,
                    List.of(String.join(", ", columns)));
        }
    }
}
