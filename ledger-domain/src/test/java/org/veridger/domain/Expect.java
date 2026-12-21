// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;

/** Shared assertions of the domain tests. */
public final class Expect {

    private Expect() {
    }

    /** The call fails with a {@link LedgerException} that carries {@code code}. */
    public static LedgerException failsWith(ErrorCode code, ThrowingCallable call) {
        LedgerException[] caught = new LedgerException[1];
        assertThatThrownBy(call).isInstanceOfSatisfying(LedgerException.class, e -> {
            assertThat(e.code()).as("code of %s", e).isEqualTo(code);
            caught[0] = e;
        });
        return caught[0];
    }

    /** Asserts that the call fails with a {@link LedgerException} that carries {@code code}. */
    public static void assertFailsWith(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(LedgerException.class,
                e -> assertThat(e.code()).as("code of %s", e).isEqualTo(code));
    }

    public static LedgerException invalid(ThrowingCallable call) {
        return failsWith(ValidationCode.VALIDATION_FAILED, call);
    }

    /** Asserts that the call fails with {@link ValidationCode#VALIDATION_FAILED}. */
    public static void assertInvalid(ThrowingCallable call) {
        assertFailsWith(ValidationCode.VALIDATION_FAILED, call);
    }
}
