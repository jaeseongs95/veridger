// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Process exit codes of every command. */
@RequiredArgsConstructor
public enum ExitStatus {

    SUCCESS(0),
    FAILURE(1),
    USAGE(2),
    /** The command stopped because a step that only the operator can do is missing (a rerun continues where it stopped). */
    OPERATOR_STEP(3);

    @Getter
    private final int code;
}
