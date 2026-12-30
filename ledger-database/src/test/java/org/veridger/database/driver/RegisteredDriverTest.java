// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8426")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:postgresql://host/db?password={my}secret&ssl=true | jdbc:postgresql://host/db?password=***&ssl=true",
        "jdbc:mysql://host/db?passwd={p1}p2{p3}&ssl=true | jdbc:mysql://host/db?passwd=***&ssl=true",
        "jdbc:sqlserver://host;password={a;b}}c}tail;encrypt=true | jdbc:sqlserver://host;password=***;encrypt=true",
        "jdbc:sqlserver://host;pwd={a}{b;c}d;encrypt=true | jdbc:sqlserver://host;pwd=***;encrypt=true",
        "jdbc:sqlserver://host;password=ab{cd;encrypt=true | jdbc:sqlserver://host;password=***;encrypt=true"})
    @DisplayName("a password parameter is masked up to the next delimiter outside braces, whatever braces it holds")
    void aPasswordWithBracesIsMaskedUpToTheDelimiter(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8427")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:postgresql://host:5432/db?user=a@b | jdbc:postgresql://host:5432/db?user=a@b",
        "jdbc:sqlserver://host:1433;user=sa@corp;encrypt=true | jdbc:sqlserver://host:1433;user=sa@corp;encrypt=true",
        "jdbc:postgresql://[::1]:5432/db?user=a@b | jdbc:postgresql://[::1]:5432/db?user=a@b",
        "jdbc:postgresql://host/db?user=a:b@c | jdbc:postgresql://host/db?user=a:b@c",
        "jdbc:postgresql://user:secret@host/db?user=a@b | jdbc:postgresql://user:***@host/db?user=a@b",
        "jdbc:postgresql://user:1234/a@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:my&pwd=1@host/db | jdbc:postgresql://user:***@host/db"})
    @DisplayName("only the password between a user name and the host is masked, not an at sign of a parameter")
    void onlyARealUserInfoIsMasked(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8615")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:postgresql://user:?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:123?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:/secret?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:p@ss&foo=bar@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:p@ss?foo=bar@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:p@ss;foo=bar@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:,secret?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:;secret?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:;a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:a@b@c@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user@host/db | jdbc:postgresql://user@host/db",
        "jdbc:postgresql://user:?a=1@host:5432/db?user=a@b | jdbc:postgresql://user:***@host:5432/db?user=a@b",
        "jdbc:postgresql://user:123/x?a=1@host/db | jdbc:postgresql://user:***@host/db",
        "jdbc:postgresql://user:123;a=1@host | jdbc:postgresql://user:***@host",
        "jdbc:mysql://user:9;x=1@host:3306/db | jdbc:mysql://user:***@host:3306/db"})
    @DisplayName("a password that begins like a port or a parameter, or holds an at sign before what looks like a parameter, "
            + "is masked whole")
    void aPasswordThatLooksLikeAPortOrAParameterIsMaskedWhole(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8616")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:sqlserver://h;password={a}b&c;encrypt=true | jdbc:sqlserver://h;password=***;encrypt=true",
        "jdbc:sqlserver://h;password=a&b;encrypt=true | jdbc:sqlserver://h;password=***;encrypt=true",
        "jdbc:postgresql://h/db?password=foo;bar&ssl=true | jdbc:postgresql://h/db?password=***&ssl=true",
        "jdbc:postgresql://h/db?user=u&password=a;b;c | jdbc:postgresql://h/db?user=u&password=***",
        "jdbc:mysql://h/db?trustStorePassword=a;b&x=1 | jdbc:mysql://h/db?trustStorePassword=***&x=1"})
    @DisplayName("a password parameter of a query ends at an ampersand and one of a property list at a semicolon, and the other "
            + "of the two is part of it")
    void aPasswordParameterEndsAtTheDelimiterOfItsForm(String url, String shown) {
        assertThat(RegisteredDriver.sanitize(url)).isEqualTo(shown);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8428")
    @Test
    @DisplayName("a URL of 40 KB with many at signs, braces or slashes is masked the same way")
    void aLargeUrlIsMasked() {
        assertThat(RegisteredDriver.sanitize("jdbc:postgresql://u:" + "@".repeat(40_000))).isEqualTo("jdbc:postgresql://u:***@");
        String slashes = "jdbc:postgresql:" + "//a".repeat(14_000) + ":secret";
        assertThat(RegisteredDriver.sanitize(slashes)).isEqualTo(slashes);
        assertThat(RegisteredDriver.sanitize("jdbc:sqlserver://host;password={" + "}}".repeat(20_000) + ";tail"))
                .isEqualTo("jdbc:sqlserver://host;password=***");
    }
}
