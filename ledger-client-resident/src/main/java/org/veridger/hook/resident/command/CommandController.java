// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serial;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.client.ClientCommands;
import org.veridger.commandline.CliOutput;
import org.veridger.hookclient.CommandAnswer;
import org.veridger.hookclient.CommandRequest;

/**
 * {@code POST /command}: a command line of {@code ledger-cli} in the body, what the command says in the body of the response as it
 * says it, and its exit code at the end ({@link CommandAnswer}). The secret was checked before the request got this far. The command
 * line, the variables and the input can hold secrets, so none of them is written to the log.
 */
@RestController
@Slf4j
@RequiredArgsConstructor
class CommandController {

    private final ObjectProvider<ClientCommands> commands;

    @PostMapping("/command")
    void run(HttpServletRequest request, HttpServletResponse response) throws IOException {
        CommandRequest command;
        try {
            command = CommandRequest.decode(request.getInputStream());
        } catch (IOException malformed) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        CommandAnswer answer = new CommandAnswer(response.getOutputStream());
        try {
            answer.exit(commands.getObject().run(command, new CallerOutput(answer)));
        } catch (CallerGoneException stopped) {
            LOG.debug("The caller of a command has gone, so the command was stopped.", stopped);
        }
    }

    /** Nobody takes what the command says: the caller has ended, and the command ends with it. */
    private static final class CallerGoneException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        CallerGoneException(IOException cause) {
            super(cause);
        }
    }

    /** Sends each line to the caller at once. */
    private record CallerOutput(CommandAnswer answer) implements CliOutput {

        @Override
        public void info(String text) {
            try {
                answer.out(text);
            } catch (IOException gone) {
                throw new CallerGoneException(gone);
            }
        }

        @Override
        public void warn(String text) {
            try {
                answer.err(text);
            } catch (IOException gone) {
                throw new CallerGoneException(gone);
            }
        }
    }
}
