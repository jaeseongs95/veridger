// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The JDBC URL as a message shows it. */
@VeridgerKind("UNIT")
class RegisteredDriverTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8065")
    @ParameterizedTest
    @CsvSource({
        "jdbc:postgresql://user:p@ss@host/db, jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:p/a@ss@host:5432/db, jdbc:postgresql://user:***@host:5432/db",
        "jdbc:postgresql://us@er:secret@host/db, jdbc:postgresql://us@er:***@host/db",
        "jdbc:postgresql://:secret@host/db, jdbc:postgresql://:***@host/db",
        "jdbc:postgresql://user:p@ss@host/db?password=a@b&ssl=true, jdbc:postgresql://user:***@host/db?password=***&ssl=true",
        "jdbc:oracle:thin:scott/tiger@//host:1521/service, jdbc:oracle:thin:scott/***@//host:1521/service",
        "jdbc:oracle:thin:scott/ti@ger@host:1521:sid, jdbc:oracle:thin:scott/***@host:1521:sid",
        "jdbc:oracle:thin:@//host:1521/service, jdbc:oracle:thin:@//host:1521/service",
        "jdbc:postgresql://user@host:5432/db, jdbc:postgresql://user@host:5432/db",
        "jdbc:postgresql://127.0.0.1:5432/db, jdbc:postgresql://127.0.0.1:5432/db"})
    @DisplayName("a password in a JDBC URL is masked whole, also one that holds an at sign or a slash, and a URL without one stays as it is")
    void aPasswordIsMaskedWhole(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }
}
