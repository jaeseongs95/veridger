// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.compat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecation.Kind;
import org.veridger.domain.rule.Deprecations;

/** CMP-25: a service logs each deprecated setting that its configuration sets, once, with its release and replacement. */
@VeridgerKind("UNIT")
class DeprecatedSettingsTest {

    private static final Deprecations LIST = new Deprecations(List.of(
            new Deprecation(Kind.SETTING, "ledger.old.key", "15.1.0", "ledger.new.key"),
            new Deprecation(Kind.SETTING, "ledger.unset.key", "15.1.0", "ledger.other.key"),
            new Deprecation(Kind.TOOL, "ledger_old", "15.1.0", "ledger_new")));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1502")
    @Test
    @DisplayName("CMP-25 a deprecated setting that is set is logged with since, the major version that removes it and its replacement; an unset one and the other kinds are not")
    void aSetDeprecatedSettingIsLogged() {
        MockEnvironment environment = new MockEnvironment().withProperty("ledger.old.key", "x")
                .withProperty("ledger_old", "y");
        assertThat(new DeprecatedSettings(environment, LIST).warnings()).containsExactly(
                "the setting ledger.old.key is deprecated since 15.1.0 and will be removed in 16.0.0; use ledger.new.key instead");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1503")
    @Test
    @DisplayName("CMP-25 the service reads the deprecations of this release: none of its settings is logged when none is deprecated")
    void theServiceReadsTheListOfTheProduct() {
        MockEnvironment environment = new MockEnvironment();
        Deprecations.PRODUCT.of(Kind.SETTING).forEach(entry -> environment.setProperty(entry.name(), "x"));
        assertThat(new DeprecatedSettingsConfiguration().deprecatedSettings(environment).warnings())
                .hasSize(Deprecations.PRODUCT.of(Kind.SETTING).size());
    }
}
