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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8409")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:sqlserver://host:1433;user=sa;password={a;b}}c};encrypt=true | jdbc:sqlserver://host:1433;user=sa;password=***;encrypt=true",
        "jdbc:sqlserver://host:1433;user=sa;password={a;b};encrypt=true | jdbc:sqlserver://host:1433;user=sa;password=***;encrypt=true",
        "jdbc:sqlserver://host:1433;Password = s3cret;encrypt=true | jdbc:sqlserver://host:1433;Password = ***;encrypt=true",
        "jdbc:mysql://host/db?passwd=s3cret&ssl=true | jdbc:mysql://host/db?passwd=***&ssl=true",
        "jdbc:sqlserver://host;password={open | jdbc:sqlserver://host;password=***"})
    @DisplayName("a password parameter is masked whole, also one in braces that holds a semicolon or an escaped brace, one with spaces around its equals sign, and one named passwd")
    void aPasswordParameterIsMaskedWhole(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }
}
