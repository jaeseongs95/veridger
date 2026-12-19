// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/** The {@code kind} of a line of the Veridger test manifest v2: the header, a case or a result. */
enum LineKind {
    HEADER("header"),
    CASE("case"),
    RESULT("result");

    private final String token;

    LineKind(String token) {
        this.token = token;
    }

    /** The value of the field {@code kind} in the file. */
    String token() {
        return token;
    }

    /** The kind a line names; empty for a value that is not one of the three. */
    static Optional<LineKind> ofToken(String value) {
        return Arrays.stream(values()).filter(kind -> Objects.equals(kind.token, value)).findFirst();
    }
}
