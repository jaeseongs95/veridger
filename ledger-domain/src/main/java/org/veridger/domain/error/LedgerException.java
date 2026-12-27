// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.io.Serial;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * Root of every business failure. The message text is not carried here: it is resolved from the message bundle
 * through {@code code().messageKey()} and {@link #args()}; {@link #getMessage()} is a technical summary for logs.
 *
 * <p>A failure stays in its process: no part of the program serializes one. The fields are transient because their types do not
 * promise to be serializable.
 */
@Getter
public abstract sealed class LedgerException extends RuntimeException
        permits TrustException, ValidationException, TransitionException, ConflictException, LookupException,
        AdminException, InfrastructureException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient ErrorCode code;
    /** Positional arguments of the message pattern. */
    private final transient List<String> args;
    /** Machine-readable context (for example valid codes); values are always lists. */
    private final transient Map<String, List<String>> details;

    protected LedgerException(ErrorCode code, List<String> args, Map<String, List<String>> details,
            @Nullable Throwable cause) {
        super(code.token() + " " + args, cause);
        this.code = code;
        this.args = List.copyOf(args);
        this.details = Map.copyOf(details);
    }

    public ErrorCategory category() {
        return code.category();
    }

    /**
     * The same failure with more context (for example the position of the failing operation of a batch). The
     * returned exception has the same type, code, arguments and cause; keys of {@code extra} win over equal keys.
     */
    public final LedgerException withDetails(Map<String, List<String>> extra) {
        Map<String, List<String>> merged = new LinkedHashMap<>(details);
        merged.putAll(extra);
        LedgerException copy = copyWith(merged);
        copy.setStackTrace(getStackTrace());
        return copy;
    }

    /** A new instance of the same exception type with {@code newDetails} as its details. */
    protected abstract LedgerException copyWith(Map<String, List<String>> newDetails);
}
