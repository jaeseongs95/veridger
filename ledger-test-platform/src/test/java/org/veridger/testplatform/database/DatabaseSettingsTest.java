// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class DatabaseSettingsTest {

    private static Map<String, String> properties(String url) {
        Map<String, String> properties = new HashMap<>();
        properties.put(DatabaseSettings.URL_PROPERTY, url);
        properties.put(DatabaseSettings.USER_PROPERTY, "ags_it_7");
        properties.put(DatabaseSettings.APP_USER_PROPERTY, "ags_it_8");
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5974")
    @Test
    @DisplayName("the base database is the last segment of the URL, and the URL of another database keeps host, port and parameters")
    void urlOfAnotherDatabaseKeepsTheRest() {
        DatabaseSettings settings = DatabaseSettings.from(properties("jdbc:postgresql://127.0.0.1:55493/ags_it_7?sslmode=disable")::get);

        assertThat(settings.baseDatabase()).isEqualTo("ags_it_7");
        assertThat(settings.urlOf("ags_it_7_tpl_0123456789ab"))
                .isEqualTo("jdbc:postgresql://127.0.0.1:55493/ags_it_7_tpl_0123456789ab?sslmode=disable");
        assertThat(DatabaseSettings.from(properties("jdbc:postgresql://db/ledger_test")::get).urlOf("ledger_test_c1"))
                .isEqualTo("jdbc:postgresql://db/ledger_test_c1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5975")
    @ParameterizedTest
    @ValueSource(strings = {"jdbc:h2:mem:x", "jdbc:postgresql://host/", "jdbc:postgresql://host/Ledger", "jdbc:postgresql://host/a-b",
            "jdbc:postgresql://host/x;drop"})
    @DisplayName("a URL that is not PostgreSQL or whose database name would need quoting is refused with the name of the property")
    void anUnusableUrlIsRefused(String url) {
        assertThatThrownBy(() -> DatabaseSettings.from(properties(url)::get)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(DatabaseSettings.URL_PROPERTY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5976")
    @Test
    @DisplayName("a database name that would need quoting is refused when a URL is made for it")
    void urlOfRefusesAnUnplainName() {
        DatabaseSettings settings = DatabaseSettings.from(properties("jdbc:postgresql://h/base")::get);

        assertThatThrownBy(() -> settings.urlOf("base; DROP")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> settings.urlOf("Base")).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5977")
    @Test
    @DisplayName("a missing property fails with its name; an account that is not a plain name is refused")
    void missingPropertyAndBadAccount() {
        Map<String, String> missing = properties("jdbc:postgresql://h/base");
        missing.remove(DatabaseSettings.APP_USER_PROPERTY);
        assertThatThrownBy(() -> DatabaseSettings.from(missing::get)).hasMessageContaining(DatabaseSettings.APP_USER_PROPERTY);

        Map<String, String> bad = properties("jdbc:postgresql://h/base");
        bad.put(DatabaseSettings.USER_PROPERTY, "owner\"; --");
        assertThatThrownBy(() -> DatabaseSettings.from(bad::get)).hasMessageContaining(DatabaseSettings.USER_PROPERTY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5978")
    @Test
    @DisplayName("a password is the first line of its file; a missing or empty file fails with the property and the path, never a content")
    void passwordFiles(@TempDir Path dir) throws IOException {
        Path owner = Files.writeString(dir.resolve("owner.pw"), "s3cret-owner\r\nsecond line", StandardCharsets.UTF_8);
        Path empty = Files.writeString(dir.resolve("empty.pw"), "\nnot-a-password", StandardCharsets.UTF_8);
        Map<String, String> properties = properties("jdbc:postgresql://h/base");
        properties.put(DatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, owner.toString());
        properties.put(DatabaseSettings.APP_PASSWORD_FILE_PROPERTY, empty.toString());
        DatabaseSettings settings = DatabaseSettings.from(properties::get);

        assertThat(settings.ownerPassword()).contains("s3cret-owner");
        assertThatThrownBy(settings::appPassword).hasMessageContaining(DatabaseSettings.APP_PASSWORD_FILE_PROPERTY)
                .hasMessageContaining(empty.toString()).hasMessageNotContaining("not-a-password");
        assertThat(settings.toString()).doesNotContain("s3cret-owner").doesNotContain(owner.toString());

        properties.put(DatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY, dir.resolve("absent.pw").toString());
        assertThatThrownBy(DatabaseSettings.from(properties::get)::ownerPassword).hasMessageContaining("does not exist");

        properties.remove(DatabaseSettings.OWNER_PASSWORD_FILE_PROPERTY);
        assertThat(DatabaseSettings.from(properties::get).ownerPassword()).isEmpty();
    }
}
