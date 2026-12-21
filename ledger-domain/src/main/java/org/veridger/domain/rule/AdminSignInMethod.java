// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Closed set of primary owner sign-in methods persisted for admin-web session families. */
public enum AdminSignInMethod {
    PASSKEY,
    OIDC,
    TOKEN;

    /** Parses a persisted or trimmed sign-in method name case-insensitively without string switch bytecode. */
    public static Optional<AdminSignInMethod> parse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        for (AdminSignInMethod method : values()) {
            if (Objects.equals(method.name(), normalized)) {
                return Optional.of(method);
            }
        }
        return Optional.empty();
    }
}
