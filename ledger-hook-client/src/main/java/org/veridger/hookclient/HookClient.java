// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;

/**
 * Carries a hook call to the resident program: finds the program that runs for the key folder, starts it if there is none
 * (or replaces it if it is of another build), asks it, and gives its answer back. There is one retry in the whole call and it
 * is not blind: it happens only when the program did not take the call (it was ending, or another program replaced it between
 * the look at the address file and the request), and then the address file is looked at again, a program is started if needed,
 * and the call is made once more. A failure after the program took the call is never asked again.
 */
public final class HookClient {

    /** How long a call waits for a program to be started: below the 10 seconds the hosts allow a hook. */
    static final long START_DEADLINE_MILLIS = 8_000;

    /** How long a call waits for its answer: below the 10 seconds the hosts allow a hook. */
    static final int ANSWER_TIMEOUT_MILLIS = 9_000;

    /**
     * How long the word {@code start} waits for a program to be started. No host runs it: the installers and the login services
     * do (the Scheduled Task, the systemd user service, the launchd agent), so the 10 seconds of a hook do not bind it, and a
     * cold start on a loaded PC can take longer than {@link #START_DEADLINE_MILLIS}. It stays well below the 120 seconds that
     * the systemd user service of the installer allows its start ({@code TimeoutStartSec}), so that the service reports the
     * failure of {@code start} itself and is never stopped by systemd for being slow.
     */
    static final long START_COMMAND_DEADLINE_MILLIS = 60_000;

    private final ResidentJar jar;
    private final ResidentFinder finder;
    private final ResidentClient client;
    private final ResidentLauncher launcher;
    private final ResidentProcess processes;

    HookClient(ResidentJar jar, ResidentFinder finder, ResidentClient client, ResidentLauncher launcher,
            ResidentProcess processes) {
        this.jar = jar;
        this.finder = finder;
        this.client = client;
        this.launcher = launcher;
        this.processes = processes;
    }

    /**
     * The client for this environment.
     *
     * @throws IOException              if the resident program file next to the client cannot be read
     * @throws IllegalArgumentException if the home folder of the account is not usable
     */
    public static HookClient of(ClientEnvironment environment) throws IOException {
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(environment.clientJar());
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentFinder finder = new ResidentFinder(addressFile, processes);
        ResidentClient client = new ResidentClient(new Wire(), ANSWER_TIMEOUT_MILLIS);
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, finder, client, processes, addressFile);
        return new HookClient(jar, finder, client, launcher, processes);
    }

    /** The answer of the resident program to this call. */
    public HookAnswer call(HookCall call) throws ResidentException, IOException {
        ResidentAddress address = running();
        try {
            return client.call(address, call);
        } catch (ResidentUnreachableException notTaken) {
            launcher.awaitGone(address);
            if (processes.isLive(address)) {
                // alive, yet it took no call for the whole wait: it is not ending, it is broken (a program that ends leaves
                // within seconds), so it is replaced
                processes.destroy(address);
                launcher.awaitGone(address);
            }
            return client.call(launcher.ensureRunning(START_DEADLINE_MILLIS), call);
        }
    }

    /**
     * Makes sure the resident program of this build runs for this key folder and waits until it is ready: nothing to do when it
     * runs already (the same build), the replacement flow of {@link ResidentLauncher} when one of another build runs, a start when
     * there is none. The installation, the update and the login services call it, so that the program is up before the first hook
     * call; a call that finds no program starts one itself, as the recovery after a restart of the PC. It waits for the start up to
     * {@link #START_COMMAND_DEADLINE_MILLIS}, not the deadline of a host call: a host call that comes meanwhile does not wait
     * for it longer than its own deadline ({@link ResidentLauncher}: it does not take the startup lock that this start holds).
     */
    public void start() throws ResidentException, IOException {
        if (!(finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable)) {
            launcher.ensureRunning(START_COMMAND_DEADLINE_MILLIS);
        }
    }

    /** Ends the resident program of this key folder if there is one, whatever its build. */
    public void stop() throws ResidentException, IOException {
        ResidentAddress address = switch (finder.find(jar.build())) {
            case ResidentFinder.Lookup.Usable usable -> usable.address();
            case ResidentFinder.Lookup.OtherBuild other -> other.address();
            case ResidentFinder.Lookup.Nothing nothing -> null;
        };
        if (address != null) {
            launcher.retire(address);
        }
    }

    private ResidentAddress running() throws ResidentException, IOException {
        if (finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable usable) {
            return usable.address();
        }
        return launcher.ensureRunning(START_DEADLINE_MILLIS);
    }
}
