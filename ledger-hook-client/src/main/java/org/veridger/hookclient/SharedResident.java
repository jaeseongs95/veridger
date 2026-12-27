// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * The resident program that runs, whatever its build, for a client that lasts longer than one call: only the hook replaces a program
 * by one of its own build. Where none runs, the one next to the client is started.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class SharedResident {

    private final ResidentFinder finder;
    private final ResidentLauncher launcher;
    private final ResidentClient client;

    static SharedResident of(ClientEnvironment environment) throws IOException {
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = AddressFile.of(state.addressFile());
        ResidentFinder finder = ResidentFinder.ofAnyBuild(addressFile, processes);
        ResidentClient client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS, finder);
        return new SharedResident(finder, ResidentLauncher.of(state, environment, ResidentJar.besideClient(environment.clientJar()),
                finder, client, processes, addressFile), client);
    }

    /**
     * The answer to a message of an agent. A program that has not taken it is waited for until it is gone, and the message goes to the
     * next one; a message that a program has taken is never sent again.
     */
    McpAnswer send(String method, McpSession session, byte[] message) throws ResidentException, IOException {
        Optional<ResidentAddress> live = finder.live();
        ResidentAddress address = live.isPresent() ? live.orElseThrow() : started();
        try {
            return client.mcp(address, method, session, message);
        } catch (ResidentUnreachableException notTaken) {
            launcher.awaitEndOf(address, Deadline.none());
            return client.mcp(started(), method, session, message);
        }
    }

    /** As {@link #send} without a message, but empty when no program runs: none is started for it. */
    Optional<McpAnswer> sendIfRunning(String method, McpSession session) throws ResidentException, IOException {
        Optional<ResidentAddress> live = finder.live();
        return live.isPresent() ? Optional.of(client.mcp(live.orElseThrow(), method, session, new byte[0])) : Optional.empty();
    }

    private ResidentAddress started() throws ResidentException {
        return launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);
    }
}
