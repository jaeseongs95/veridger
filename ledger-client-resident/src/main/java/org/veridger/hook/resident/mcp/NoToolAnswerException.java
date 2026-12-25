// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.Serial;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * The server did not carry out a call that a file tool made for an agent, for example because it does not know the MCP session any
 * more. The agent gets this answer as if it had made the call, since it can start a new session and this program cannot.
 */
@Getter
@RequiredArgsConstructor
final class NoToolAnswerException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** The answer, whose body is still to be read and closed. */
    private final transient ClientHttpResponse answer;
}
