// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Consumer;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** The assertion of a refused input: a test names what was refused and why, not only that something was. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Refusals {

    /** The failure is a failure of the ledger with exactly this code and these arguments. */
    public static Consumer<Throwable> failedWith(ErrorCode code, String... args) {
        return failure -> assertThat(failure).isInstanceOfSatisfying(LedgerException.class, failed -> {
            assertThat(failed.code()).as("code of %s", failed).isEqualTo(code);
            assertThat(failed.args()).as("arguments of %s", failed).isEqualTo(List.of(args));
        });
    }

    /** The failure is a validation failure whose first issue has exactly this path, this reason and these reason arguments. */
    public static Consumer<Throwable> refusal(String path, ValidationReason reason, String... args) {
        return failure -> assertThat(failure).isInstanceOfSatisfying(ValidationException.class, refused -> {
            ValidationIssue issue = refused.issues().getFirst();
            assertThat(issue.path()).as("path of %s", issue).isEqualTo(path);
            assertThat(issue.reason()).as("reason of %s", issue).isEqualTo(reason);
            assertThat(issue.reasonArgs()).as("arguments of %s", issue).isEqualTo(List.of(args));
        });
    }
}
