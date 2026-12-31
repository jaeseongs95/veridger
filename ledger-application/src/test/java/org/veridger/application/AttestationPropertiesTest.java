// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.context.properties.bind.validation.ValidationBindHandler;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.AttestationProperties;

/** SVC-GATE-34: the setting {@code ledger.attestation.window} (no Spring context: the binder of Spring Boot alone). */
@VeridgerKind("UNIT")
class AttestationPropertiesTest {

    private static final ValidatorFactory VALIDATORS = Validation.buildDefaultValidatorFactory();

    private static AttestationProperties bind(Map<String, String> properties) {
        // a converter of this Binder alone (an editor initializer makes one): the shared one of Boot fills its editors
        // lazily without a lock, test classes run concurrently, and a lost race leaves "no converter" (for example
        // String -> Path) cached for the whole JVM
        return new Binder(List.of(new MapConfigurationPropertySource(properties)), null, null,
                _ -> { }).bindOrCreate("ledger.attestation", Bindable.of(AttestationProperties.class),
                        new ValidationBindHandler(new SpringValidatorAdapter(VALIDATORS.getValidator())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1103")
    @Test
    @DisplayName("SVC-GATE-34: ledger.attestation.window is a Duration in a @ConfigurationProperties record whose default is 5 minutes")
    void gate34_defaultIsFiveMinutes() {
        assertThat(AttestationProperties.class.isRecord()).isTrue();
        assertThat(AttestationProperties.class.getAnnotation(ConfigurationProperties.class).prefix())
                .isEqualTo("ledger.attestation");
        assertThat(bind(Map.of()).window()).isEqualTo(Duration.ofMinutes(5));
        assertThat(AttestationProperties.DEFAULT_WINDOW).isEqualTo("PT5M");
        assertThat(bind(Map.of("ledger.attestation.window", "PT2M")).window()).isEqualTo(Duration.ofMinutes(2));
        assertThat(bind(Map.of("ledger.attestation.window", "90s")).window()).isEqualTo(Duration.ofSeconds(90));
        assertThat(bind(Map.of("ledger.attestation.window", "PT1S")).window()).isEqualTo(Duration.ofSeconds(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1102")
    @Test
    @DisplayName("SVC-GATE-34: a zero, negative or under-one-second window, or a null, is refused (the start stops)")
    void gate34_unusableWindowsAreRefused() {
        for (String window : new String[] {"PT0S", "0s", "-1s", "-PT5M", "PT0.5S", "PT0.999S"}) {
            assertThatThrownBy(() -> bind(Map.of("ledger.attestation.window", window)))
                    .as("the window %s", window)
                    .isInstanceOf(BindException.class)
                    .rootCause().isInstanceOf(BindValidationException.class)
                    .hasMessageContaining("ledger.attestation").hasMessageContaining("window");
        }
        for (@Nullable Duration window : new @Nullable Duration[] {Duration.ZERO, Duration.ofSeconds(-1), Duration.ofMillis(999), null}) {
            assertThat(VALIDATORS.getValidator().validate(new AttestationProperties(window)))
                    .as("the window %s", window)
                    .extracting(violation -> violation.getPropertyPath().toString()).containsExactly("window");
        }
    }
}
