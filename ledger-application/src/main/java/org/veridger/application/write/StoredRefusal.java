// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Map;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorCategory;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;

/**
 * What a refusal says, kept until its caller asks for it: the call that asks is refused with the same code, arguments and
 * issues as if the work had been done while it waited.
 */
record StoredRefusal(ErrorCategory category, String code, List<String> args, List<ValidationIssue> issues,
        Map<String, List<String>> details) {

    static StoredRefusal of(LedgerException refused) {
        return new StoredRefusal(refused.category(), refused.code().token(), refused.args(),
                refused instanceof ValidationException invalid ? invalid.issues() : List.of(), refused.details());
    }

    LedgerException restored() {
        LedgerException refused = switch (category) {
            case TRUST -> new TrustException(TrustCode.valueOf(code), args);
            case VALIDATION -> new ValidationException(ValidationCode.valueOf(code), args, issues, Map.of(), null);
            case TRANSITION -> new TransitionException(TransitionCode.valueOf(code), args);
            case CONFLICT -> new ConflictException(ConflictCode.valueOf(code), args);
            case LOOKUP -> new LookupException(LookupCode.valueOf(code), args);
            case ADMIN -> new AdminException(AdminCode.valueOf(code), args);
            case INFRASTRUCTURE -> new InfrastructureException(InfrastructureCode.valueOf(code), args);
        };
        return refused.withDetails(details);
    }
}
