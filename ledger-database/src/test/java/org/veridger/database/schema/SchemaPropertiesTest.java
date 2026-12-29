// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.FieldError;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Configuration binding and validation tests for {@link SchemaProperties}. */
@VeridgerKind("UNIT")
class SchemaPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SchemaProperties.class)
    static class PropertiesConfig {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7591")
    @Test
    void defaultsToLedgerWhenNameIsUnset() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchemaProperties.class).name()).isEqualTo(SchemaProperties.DEFAULT_NAME);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7592")
    @ParameterizedTest
    @ValueSource(strings = {"ledger", "my_ledger", "a", "a1_b2"})
    void acceptsValidSchemaNames(String name) {
        runner.withPropertyValues("ledger.schema.name=" + name).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchemaProperties.class).name()).isEqualTo(name);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7593")
    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "public", "information_schema", "pg_", "pg_catalog", "pg_ledger", "Ledger", "1ledger", "a-b",
            "a123456789012345678901234567890"})
    void rejectsBlankPublicSystemAndMalformedSchemaNames(String name) {
        runner.withPropertyValues("ledger.schema.name=" + name).run(context -> assertThat(context).getFailure().rootCause()
                .isInstanceOfSatisfying(BindValidationException.class, refused -> assertThat(refused.getValidationErrors())
                        .isNotEmpty().allSatisfy(error -> assertThat(error).isInstanceOfSatisfying(FieldError.class,
                                field -> assertThat(field.getField()).isEqualTo("name")))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7757")
    @Test
    void rejectsNullNameInConstructor() {
        assertThatThrownBy(() -> new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null))
                .isInstanceOf(NullPointerException.class);
    }
}
