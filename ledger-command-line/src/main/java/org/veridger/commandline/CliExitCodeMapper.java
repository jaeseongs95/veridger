// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.stereotype.Component;

/** Boot standard path from a failed runner to the process exit code (0 means "not mine", Boot then uses 1). */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CliExitCodeMapper implements ExitCodeExceptionMapper {

    private final CliErrorTranslator translator;

    /** The mapper where no container makes one. */
    static CliExitCodeMapper over(CliErrorTranslator translator) {
        return new CliExitCodeMapper(translator);
    }

    @Override
    public int getExitCode(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof CliException refusal) {
                return translator.translate(refusal).status().code();
            }
        }
        return 0;
    }
}
