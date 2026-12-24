// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The host a hook invocation serves; the first command line argument of the jar. Each client carries the one vendor
 * that its authors are signed with ({@code claude:...}, {@code codex:...}, {@code gemini:...}: the Antigravity host is
 * Google's, hence {@link Vendor#GEMINI}), so the pairing of client and vendor is stated here and nowhere else.
 */
@RequiredArgsConstructor
public enum Client {
    CLAUDE("claude", Vendor.CLAUDE),
    CODEX("codex", Vendor.CODEX),
    ANTIGRAVITY("antigravity", Vendor.GEMINI);

    /** The exact command line spelling, lower case. */
    @Getter
    private final String argument;
    /** The vendor of the authors that this client's attestations are signed for. */
    @Getter(AccessLevel.PACKAGE)
    private final Vendor vendor;

    /** Parses the command line argument; only the exact spellings are accepted. */
    public static Optional<Client> fromArgument(@Nullable String argument) {
        return Arrays.stream(values()).filter(client -> Objects.equals(client.argument, argument)).findFirst();
    }

    /** {@code claude|codex|antigravity}, for the usage message. */
    public static String choices() {
        return Arrays.stream(values()).map(Client::argument).collect(Collectors.joining("|"));
    }
}
