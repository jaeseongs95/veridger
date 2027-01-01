// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import org.jspecify.annotations.Nullable;
import java.io.Serial;
import lombok.Getter;
import org.veridger.domain.error.AdminCode;
import org.springframework.security.core.AuthenticationException;

/** An authentication failure that has a code of the external contract (the failure handlers turn it into a problem). */
public final class AdminAuthenticationException extends AuthenticationException {

    @Serial
    private static final long serialVersionUID = 1L;

    @Getter
    private final transient AdminCode code;

    /** {@code cause} is what failed underneath, {@code null} when the refusal is the failure itself. */
    public AdminAuthenticationException(AdminCode code, @Nullable Throwable cause) {
        super(code.token());
        // the constructor of the framework that takes a cause does not take none
        if (cause != null) {
            initCause(cause);
        }
        this.code = code;
    }
}
