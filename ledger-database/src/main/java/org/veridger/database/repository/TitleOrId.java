// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The narrowing of a list of records to those whose title or id contains a text, whatever its case. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TitleOrId {

    static final String CONDITION = " AND (LOWER(title) LIKE LOWER(:titleOrId) ESCAPE '\\' "
            + "OR LOWER(id) LIKE LOWER(:titleOrId) ESCAPE '\\')";

    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, @Nullable String text) {
        return spec.param("titleOrId", text == null ? null : LikePattern.contains(text), Types.VARCHAR);
    }
}
