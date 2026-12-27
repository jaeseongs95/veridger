// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.veridger.files.ProcessAccount;

/**
 * The light client of a test and the parts it is made of, over a temporary folder: the home folder of the account, the temporary
 * folder of the system and the key folder are inside it, and the resident programs are real processes.
 */
record ClientSetup(ClientEnvironment environment, StateFolder state, ResidentJar jar, ResidentProcess processes,
        AddressFile addressFile, ResidentFinder finder, ResidentClient client) {

    static final String SECRET = ResidentAddress.newSecret();

    /** The {@code java} that runs the test. */
    static Path currentJava() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    /** A client jar with a program file next to it that is no program, so that a start of it ends at once; returns the client jar. */
    static Path placeholderJars(Path dir) throws IOException {
        Path clientJar = Files.writeString(dir.resolve("ledger-hook-client.jar"), "client-jar-placeholder", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(ResidentJar.FILE_NAME), "not-a-valid-jar", StandardCharsets.UTF_8);
        return clientJar;
    }

    /** The environment of a client whose folders are in {@code dir}, and which starts its programs with {@code java}. */
    static ClientEnvironment environment(Path dir, Path clientJar, Path java) throws IOException {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path temporary = Files.createDirectories(dir.resolve("tmp"));
        Path keyFolder = Files.createDirectories(dir.resolve("keys"));
        return new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""), keyFolder.toString(), java, temporary,
                clientJar);
    }

    /** The client whose folders are in {@code dir}. */
    static ClientSetup in(Path dir, Path clientJar) throws IOException {
        ClientEnvironment environment = environment(dir, clientJar, currentJava());
        return of(environment, StateFolder.locate(environment.userHome(), environment.keyFolderText()));
    }

    /** The client of this environment that keeps its state in {@code state}. */
    static ClientSetup of(ClientEnvironment environment, StateFolder state) throws IOException {
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = AddressFile.of(state.addressFile());
        ResidentFinder finder = new ResidentFinder(addressFile, processes, false);
        return new ClientSetup(environment, state, ResidentJar.besideClient(environment.clientJar()), processes, addressFile,
                finder, new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS, finder));
    }

    Path home() {
        return environment.home();
    }

    /** The protection of the state folder, which exists from now on. */
    OwnerOnlyFiles files() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(state.directory(), environment.userName());
        files.createDirectories(state.directory());
        return files;
    }

    ResidentLauncher launcher() {
        return launcher(Ticker.SYSTEM);
    }

    /** The launcher of {@link #launcher()}, whose waits run on this clock; the programs it starts are real processes too. */
    ResidentLauncher launcher(Ticker ticker) {
        return new ResidentLauncher(state, environment, jar, finder, client, new ResidentEnd(processes, ResidentLauncher.GONE_WAIT_MILLIS, ticker), addressFile, ticker, null);
    }

    HookClient hook() {
        return new HookClient(jar, finder, client, launcher(), HookClient.CALL_BUDGET_MILLIS, Ticker.SYSTEM);
    }

    /** The address of a program of this build at {@code port} that is live for the whole test: it names this JVM. */
    ResidentAddress ownAddress(int port) {
        return new ResidentAddress(port, ProcessHandle.current().pid(), processes.startOfCurrent(), jar.build(), SECRET);
    }

    /** Makes the address file name this program. */
    void publish(ResidentAddress address) throws IOException {
        addressFile.write(address, files());
    }
}
