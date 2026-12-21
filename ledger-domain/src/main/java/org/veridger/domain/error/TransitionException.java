// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.io.Serial;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Failure of category {@link ErrorCategory#TRANSITION}: state rules, evidence, fixes, merges, no-ops. */
public final class TransitionException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public TransitionException(TransitionCode code, List<String> args) {
        this(code, args, Map.of());
    }

    public TransitionException(TransitionCode code, List<String> args, @Nullable Throwable cause) {
        this(code, args, Map.of(), cause);
    }

    public TransitionException(TransitionCode code, List<String> args, Map<String, List<String>> details) {
        this(code, args, details, null);
    }

    public TransitionException(TransitionCode code, List<String> args, Map<String, List<String>> details,
            @Nullable Throwable cause) {
        super(code, args, details, cause);
    }

    @Override
    protected LedgerException copyWith(Map<String, List<String>> newDetails) {
        return new TransitionException((TransitionCode) code(), args(), newDetails, getCause());
    }
}
