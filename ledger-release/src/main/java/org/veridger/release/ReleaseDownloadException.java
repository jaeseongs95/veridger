// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.IOException;
import java.io.Serial;
import org.jspecify.annotations.Nullable;

/**
 * Raised when downloading a release asset fails due to URL policy, redirect limits, HTTP status, size caps, the time limit,
 * or network I/O. Local destination write failures use {@link TargetWriteException} instead.
 */
public final class ReleaseDownloadException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Machine-readable classification of the download failure. */
    public enum Reason {
        INVALID_URL,
        DISALLOWED_SCHEME,
        USER_INFO_FORBIDDEN,
        DISALLOWED_PORT,
        DISALLOWED_HOST,
        MISSING_LOCATION,
        TOO_MANY_REDIRECTS,
        HTTP_STATUS,
        INVALID_CONTENT_LENGTH,
        SIZE_LIMIT_EXCEEDED,
        TIMEOUT,
        NETWORK_ERROR,
        INTERRUPTED
    }

    private final Reason reason;
    private final int statusCode;

    public ReleaseDownloadException(Reason reason, String message) {
        this(reason, 0, message, null);
    }

    public ReleaseDownloadException(Reason reason, int statusCode, String message) {
        this(reason, statusCode, message, null);
    }

    public ReleaseDownloadException(Reason reason, String message, @Nullable Throwable cause) {
        this(reason, 0, message, cause);
    }

    private ReleaseDownloadException(Reason reason, int statusCode, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.statusCode = statusCode;
    }

    public Reason reason() {
        return reason;
    }

    /** HTTP status code for {@link Reason#HTTP_STATUS} responses, or {@code 0} when not applicable. */
    public int statusCode() {
        return statusCode;
    }
}
