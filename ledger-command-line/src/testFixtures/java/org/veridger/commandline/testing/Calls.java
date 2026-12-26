// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.io.InputStream;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CommandCall;

/** The calls that a test hands a command without the start of a program. The standard input of each is empty. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Calls {

    /** A call in the folder of the test JVM, for a test that looks at none of what the command says. */
    public static CommandCall silent() {
        return writing(new RecordingOutput(), CliMessages.of(List.of("commandline-messages")));
    }

    public static CommandCall writing(CliOutput output, CliMessages messages) {
        return with(new StandardEnvironment(), output, messages);
    }

    public static CommandCall with(ConfigurableEnvironment settings, CliOutput output, CliMessages messages) {
        return CommandCall.ofThisProcess(settings, InputStream.nullInputStream(), output, messages);
    }
}
