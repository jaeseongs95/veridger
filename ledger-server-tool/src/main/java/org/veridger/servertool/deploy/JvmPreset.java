// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The options of the Java virtual machine of everything this product starts, written in this one place (a preset): the
 * services (the WinSW configuration, the systemd unit) get them from here, and no other class writes a JVM option. Every Java gets
 * the default time zone: the database layer refuses to run in another one
 * ({@code UtcSessionCheck}, JVM_ZONE_NOT_UTC), and every time the product keeps is UTC. The entry point of each program also pins
 * the zone to UTC before it reads it ({@code JvmZone}), so a command given without the option (as the README gives it) runs on a
 * host whose zone is not UTC; the option stays in the definitions of the services and in the installers, so a JVM that is
 * started through them has the zone from its first moment.
 *
 * <p>A command is a JVM that lives for a few seconds, so it also keeps the JIT compiler to the C1 tier
 * ({@code -XX:TieredStopAtLevel=1}): the C2 tier never pays back what it compiles in that time. A command that only starts the
 * program, on 16 logical CPUs: 1.64 to 1.41 seconds, and the CPU time of the JVM from 6.5 to 2.6 seconds.
 *
 * <p>The installers and the updaters ({@code deploy/install.sh}, {@code deploy/install.cmd}, {@code deploy/veridger-updater.sh},
 * {@code deploy/veridger-updater.cmd}) start Java before this class can tell them
 * anything, so each defines the same options once, in one variable at its top, and uses the variable for every command; a test
 * compares them with {@link #OPTIONS}. Heap and the like are not set: the JVM sizes itself from the host (the container-aware
 * defaults of the JDK) until a measurement says otherwise.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JvmPreset {

    private static final String ZONE = "-Duser.timezone=UTC";

    /** The options for short-lived CLI commands and installers, in the order written before {@code -jar}. */
    public static final String OPTIONS = ZONE + " -XX:TieredStopAtLevel=1";

    /**
     * The options for long-running server services (systemd and WinSW): pins UTC and forces immediate JVM exit on
     * {@code OutOfMemoryError} so the service supervisor restarts the server cleanly instead of leaving a dead
     * Tomcat poller thread accepting connections without responding. {@code -XX:TieredStopAtLevel=1} keeps the JIT compiler to the
     * C1 tier, the choice the client hook already makes for its own JVM: on a host with two vCPUs the compiler threads
     * used as much CPU as the start itself, and the MCP server and the admin web that start together (a restart of both, the
     * host updater, a reboot) took 35 to 40 seconds to answer {@code /healthz}; with the option 16 to 18 seconds (the same two
     * jars, two logical CPUs, the CPU time of one JVM from about 28 to 13 seconds). The servers are light: the C2 tier
     * would pay only for a load that this product does not have.
     */
    static final String SERVICE_OPTIONS = ZONE + " -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1";

    /** {@link #OPTIONS} as the words of a command line that no shell splits. */
    public static List<String> commandArguments() {
        return List.of(OPTIONS.split(" "));
    }

    /** The arguments of a Java command line that runs a managed server service, whose argument file names its JAR. */
    static String serviceProgram(String argumentsFile) {
        return SERVICE_OPTIONS + " @" + argumentsFile;
    }
}
