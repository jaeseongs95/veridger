// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The {@code kind} of a line of the Veridger test manifest v3: the header, a test, a result or the code coverage. */
@RequiredArgsConstructor
enum LineKind {
    HEADER("header"),
    TEST("test"),
    RESULT("result"),
    COVERAGE("coverage");

    /** The value of the field {@code kind} in the file. */
    @Getter(AccessLevel.PACKAGE)
    private final String token;

    /** The kind a line names; empty for a value that is not one of the four. */
    static Optional<LineKind> ofToken(String value) {
        return Arrays.stream(values()).filter(kind -> Objects.equals(kind.token, value)).findFirst();
    }
}
