// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;

/**
 * What an error text is about, in the language of the reader. The texts of some codes begin with what was refused and which one
 * it was ("project demo not found"). The failure carries the name that the server uses, such as {@code work_rule_set}; its text
 * is {@code subject.<name>} in {@code messages/ledger-subjects}, which the message source resolves with the rest of the text.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErrorSubjects {

    /** The codes whose first argument is what the text is about. */
    private static final Set<ErrorCode> WITH_SUBJECT = Set.of(LookupCode.NOT_FOUND, ConflictCode.DUPLICATE_KEY,
            ConflictCode.CHANGED_SINCE_READ, ConflictCode.VERSION_CONFLICT, ConflictCode.CONCURRENT_MODIFICATION,
            TransitionCode.VERIFICATION_REQUIRED, TransitionCode.TESTS_INCOMPLETE, TransitionCode.CASES_NOT_RETURNED,
            TransitionCode.RULES_UNCHECKED, TransitionCode.COVERAGE_INCOMPLETE, TransitionCode.ITEMS_NOT_RETURNED,
            TrustCode.ATTESTATION_BINDING_MISMATCH);

    /** The arguments of the text of {@code code}: {@code args} as they are, except for a subject, which is a text of its own. */
    public static Object[] arguments(ErrorCode code, List<String> args) {
        Object[] arguments = args.toArray();
        if (WITH_SUBJECT.contains(code) && arguments.length > 0) {
            String subject = args.getFirst();
            arguments[0] = new DefaultMessageSourceResolvable(
                    new String[] {"subject." + subject.replace(' ', '_').replace('-', '_')}, subject);
        }
        return arguments;
    }
}
