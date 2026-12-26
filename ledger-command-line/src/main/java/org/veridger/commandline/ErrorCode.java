// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Every reason a command can be refused; each code has a message under {@link #messageKey()} in the message bundles. */
@RequiredArgsConstructor
public enum ErrorCode implements ErrorKey {

    MISSING_COMMAND("error.MISSING_COMMAND"),
    UNKNOWN_COMMAND("error.UNKNOWN_COMMAND"),
    MISSING_ARGUMENT("error.MISSING_ARGUMENT"),
    TOO_MANY_ARGUMENTS("error.TOO_MANY_ARGUMENTS"),
    SECRET_ON_COMMAND_LINE("error.SECRET_ON_COMMAND_LINE"),
    INVALID_ENCODING("error.INVALID_ENCODING"),
    UNEXPECTED_FILE_TYPE("error.UNEXPECTED_FILE_TYPE"),
    IO_FAILED("error.IO_FAILED"),
    MISSING_OPTION_VALUE("error.MISSING_OPTION_VALUE"),
    UNKNOWN_OPTION("error.UNKNOWN_OPTION"),
    INVALID_OPTION_VALUE("error.INVALID_OPTION_VALUE"),
    SEED_UNAVAILABLE("error.SEED_UNAVAILABLE"),
    TESTS_OUT_INVALID("error.TESTS_OUT_INVALID"),
    TESTS_OUT_FAILED("error.TESTS_OUT_FAILED"),
    TESTS_MIGRATE_FILE_INVALID("error.TESTS_MIGRATE_FILE_INVALID"),
    UNKNOWN_PROCESS_USER("error.UNKNOWN_PROCESS_USER");

    @Getter
    private final String messageKey;
}
