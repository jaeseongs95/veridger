// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;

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

    /** The reasons whose argument is a kind of record, which is named like a subject. */
    private static final Set<ValidationReason> OF_A_KIND = Set.of(ValidationReason.CANNOT_BE_SAVED,
            ValidationReason.HAS_NO_STATE, ValidationReason.HISTORY_KEY_UNREADABLE, ValidationReason.NOT_AN_EDITABLE_FIELD_OF);

    /**
     * The arguments of the text of {@code code}: {@code args} as they are, except for a subject and for words of the product
     * ({@link ErrorPhrase}), which are texts of their own.
     */
    public static Object[] arguments(ErrorCode code, List<String> args) {
        // the second argument of what was not found is the id that the caller gave, except for the OAuth server itself
        Object[] arguments = code == LookupCode.NOT_FOUND && args.indexOf("oauth") != 0 ? args.toArray()
                : phrases(code.token(), args);
        if (WITH_SUBJECT.contains(code) && arguments.length > 0) {
            arguments[0] = subject(args.getFirst());
        }
        return arguments;
    }

    /** The arguments of the text of {@code reason}, translated as {@link #arguments} translates those of a code. */
    public static Object[] reasonArguments(ValidationReason reason, List<String> args) {
        Object[] arguments = phrases(reason.name(), args);
        if (OF_A_KIND.contains(reason) && arguments.length > 0 && arguments[0] instanceof String kind) {
            arguments[0] = subject(kind);
        }
        return arguments;
    }

    private static Object[] phrases(String scope, List<String> args) {
        return args.stream().map(argument -> ErrorPhrase.match(scope, argument)
                .<Object>map(phrase -> new DefaultMessageSourceResolvable(new String[] {phrase.messageKey()},
                        phrase.arguments().toArray(), argument))
                .orElse(argument)).toArray();
    }

    private static DefaultMessageSourceResolvable subject(String name) {
        return new DefaultMessageSourceResolvable(new String[] {"subject." + name.replace(' ', '_').replace('-', '_')}, name);
    }
}
