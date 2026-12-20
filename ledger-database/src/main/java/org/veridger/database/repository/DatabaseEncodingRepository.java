// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Asks the database the question that proves its encoding. The query comes from {@link SqlBuilder} only; this class binds the probe
 * text, runs it and returns what the database answered. It judges nothing: the judgement is
 * {@code DatabaseEncoding} (the migrator calls both). Like the other repositories it takes the {@link JdbcClient} of the container and
 * joins the transaction of its caller, if there is one (principle 4.4).
 */
@Repository
public class DatabaseEncodingRepository {

    /**
     * What the database answered to the encoding probe: the length of the probe text and the text.
     *
     * @param length the number of code points the database counted
     * @param value the text the database gave back, null if it gave none
     */
    public record EncodingProbe(long length, String value) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public DatabaseEncodingRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** Sends {@link SqlBuilder#ENCODING_PROBE_TEXT} through the probe query and returns the length and the value it came back with. */
    public EncodingProbe encodingProbe() {
        return jdbc.sql(sqlBuilder.generateEncodingProbe())
                .param(SqlBuilder.ENCODING_PROBE_TEXT)
                .param(SqlBuilder.ENCODING_PROBE_TEXT)
                .query((rs, row) -> new EncodingProbe(rs.getLong(1), rs.getString(2)))
                .single();
    }
}
