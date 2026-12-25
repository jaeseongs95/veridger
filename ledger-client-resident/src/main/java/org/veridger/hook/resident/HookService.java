// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.io.ByteArrayOutputStream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.veridger.hook.HookCli;
import org.veridger.hook.resident.mcp.ConnectCommand;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.springframework.stereotype.Component;

/**
 * One hook call of the resident program: the call that a client sent, answered by {@link HookCli} exactly as the program that
 * was started for every call answered it (the same decisions, the same bytes on the two output streams, the same exit code).
 * The one other command is {@link ConnectCommand}, which is about this program and not about a call of a host. This is the
 * connection between the transport and the hook; it knows no HTTP and no state folder.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class HookService {

    private final HookCli cli;
    private final ConnectCommand connect;

    /** The answer to this call. */
    public HookAnswer answer(HookCall call) {
        if (ConnectCommand.isMeantBy(call)) {
            return connect.run(call);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        // the memory of the call was admitted before its body was read (CallMemory); an OutOfMemoryError is not caught here, it
        // ends the program (-XX:+ExitOnOutOfMemoryError), which the next client starts again
        int exit = cli.run(call.arguments().toArray(String[]::new), call.stdin(), out, err);
        return new HookAnswer(exit, out.toByteArray(), err.toByteArray());
    }
}
