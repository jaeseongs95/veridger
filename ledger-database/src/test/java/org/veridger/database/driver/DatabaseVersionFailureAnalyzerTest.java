// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/** The report of a start on a PostgreSQL server that is too old, as Spring Boot asks for it. */
@VeridgerKind("UNIT")
class DatabaseVersionFailureAnalyzerTest {

    private final DatabaseVersionFailureAnalyzer analyzer = new DatabaseVersionFailureAnalyzer();

    @AfterEach
    void language() {
        LocaleContextHolder.resetLocaleContext();
    }

    private FailureAnalysis reportOfAnOlderServer(Locale language) {
        LocaleContextHolder.setLocale(language);
        InfrastructureException refused = new InfrastructureException(InfrastructureCode.DATABASE_VERSION_TOO_OLD,
                List.of("16.9", "18"));
        return Objects.requireNonNull(analyzer.analyze(new IllegalStateException("the pool was not made", refused)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7557")
    @Test
    @DisplayName("an older server is reported with its version, the version that is needed and what to do, in the language of the program")
    void anOlderServerIsExplained() {
        assertThat(reportOfAnOlderServer(Locale.ENGLISH).getDescription())
                .startsWith("DATABASE_VERSION_TOO_OLD: The PostgreSQL server is version 16.9; the ledger needs PostgreSQL 18")
                .contains("upgrade the server");
        assertThat(reportOfAnOlderServer(Locale.KOREAN).getDescription())
                .startsWith("DATABASE_VERSION_TOO_OLD: PostgreSQL 서버의 버전이 16.9입니다.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7558")
    @Test
    @DisplayName("a failure with another code is left to the other analyzers")
    void anotherFailureIsNotExplained() {
        assertThat(analyzer.analyze(new InfrastructureException(InfrastructureCode.DATABASE_PRODUCT_MISMATCH,
                List.of("POSTGRESQL", "MySQL")))).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7559")
    @Test
    @DisplayName("Spring Boot finds the analyzer in this module, so every program that uses the module has it")
    void theAnalyzerIsRegistered() {
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation().load(FailureAnalyzer.class,
                SpringFactoriesLoader.ArgumentResolver.none(), (_, _, _) -> { }))
                .hasAtLeastOneElementOfType(DatabaseVersionFailureAnalyzer.class);
    }
}
