// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** DOM-032: the number of rows a caller asks for. */
@VeridgerKind("UNIT")
class MaxRowsTest {

    private static ValidationIssue onlyIssue(Throwable failure) {
        assertThat(failure).isInstanceOf(ValidationException.class);
        List<ValidationIssue> issues = ((ValidationException) failure).issues();
        assertThat(issues).hasSize(1);
        return issues.getFirst();
    }

    @DisplayName("DOM-032: max rows")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2230")
    void dom032_maxRows() {
        assertThat(MaxRows.of(1).value()).isEqualTo(1);
        assertThat(MaxRows.of(1000).value()).isEqualTo(1000);
        assertThat(MaxRows.of((byte) 5).value()).isEqualTo(5);
        assertThat(MaxRows.of((short) 10).value()).isEqualTo(10);
        assertThat(MaxRows.of(25L).value()).isEqualTo(25);
        assertThat(MaxRows.of(BigInteger.valueOf(50)).value()).isEqualTo(50);
        assertThat(MaxRows.of(new BigDecimal("50.00")).value()).isEqualTo(50);
        assertThat(MaxRows.of(50.0).value()).isEqualTo(50);
        assertThat(MaxRows.of(50.0f).value()).isEqualTo(50);
        assertThat(MaxRows.of(null)).isEqualTo(MaxRows.DEFAULT);
        assertThat(MaxRows.DEFAULT.value()).isEqualTo(50);
        for (Number outOfRange : new Number[] {
            0, -1, 1001, 0L, 1001L, 0.0, 1001.0, -5.0f, 1e20,
            BigInteger.ZERO, BigInteger.valueOf(1001),
            new BigInteger("18446744073709551666"),
            new BigInteger("-18446744073709551566"),
            BigDecimal.ZERO, new BigDecimal("1001"), new BigDecimal("1e100000")
        }) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> MaxRows.of(outOfRange)));
            assertThat(issue.path()).isEqualTo("max_rows");
            assertThat(issue.reason()).as("out of range: %s", outOfRange).isEqualTo(ValidationReason.OUT_OF_RANGE);
        }
        assertThatThrownBy(() -> new MaxRows(0)).satisfies(refusal("max_rows", ValidationReason.OUT_OF_RANGE, "1", "1000"));
        assertThatThrownBy(() -> new MaxRows(1001)).satisfies(refusal("max_rows", ValidationReason.OUT_OF_RANGE, "1", "1000"));
        for (Number nonIntegral : new Number[] {
            50.5, 50.25f, Double.NaN, Float.NaN,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            new BigDecimal("50.000000000000000001"),
            new BigDecimal("1e-100000"),
            new AtomicInteger(50)
        }) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> MaxRows.of(nonIntegral)));
            assertThat(issue.path()).isEqualTo("max_rows");
            assertThat(issue.reason()).as("non-integral: %s", nonIntegral).isEqualTo(ValidationReason.NOT_AN_INTEGER);
        }
    }
}
