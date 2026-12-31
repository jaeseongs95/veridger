// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * The instance that {@code render-deploy} makes in a temporary directory, on the platform of the host the system test runs on:
 * the one place that knows what differs. The platform is chosen by what the file system can do (the POSIX attribute
 * view: Linux; otherwise Windows), never by the name of the operating system (ARC-033).
 *
 * <ul>
 * <li>Windows: {@code --platform=windows --home=<directory>}, the settings in {@code <home>/etc}, the service definition the
 * WinSW file {@code <home>/lib/veridger.xml}. The paths of the product are drive paths without spaces, so a temporary
 * directory that has none cannot hold the instance (the test is skipped, as before).</li>
 * <li>Linux: {@code --platform=linux --root=<directory> --name=<name>}, the files of the unit below the root
 * ({@code <root>/etc/<name>}, {@code <root>/opt/<name>}, the unit {@code <root>/etc/systemd/system/<name>.service}); the
 * arguments of the unit name the paths of a real installation ({@code /etc/<name>}, {@code /opt/<name>}), which are mapped to
 * the root. Nothing that needs root runs: no account, no service, no {@code prepare-host}.</li>
 * </ul>
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class InstalledInstance {

    private static final Pattern DRIVE_PATH = Pattern.compile("[A-Za-z]:(?:/[A-Za-z0-9._+-]+)+");
    private static final Pattern WINDOWS_ARGUMENTS = Pattern.compile("<arguments>(.*?)</arguments>");
    private static final String WINDOWS_NAME = "veridger";
    private static final String LINUX_NAME = "systest";

    private enum Platform {
        LINUX, WINDOWS
    }

    private final Platform platform;
    private final Path directory;

    /**
     * The instance below {@code work}. On Windows the test is skipped (an assumption) when the directory is no drive path
     * without spaces.
     */
    static InstalledInstance on(Path work) {
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        Path directory = work.resolve(posix ? "root" : "home");
        if (!posix) {
            assumeTrue(DRIVE_PATH.matcher(slash(directory)).matches(),
                    "render-deploy --platform=windows needs a drive path without spaces for the instance home: " + directory);
        }
        return new InstalledInstance(posix ? Platform.LINUX : Platform.WINDOWS, directory);
    }

    /** The settings directory of the instance on this host (settings, registration, driver jars, the secret directory). */
    Path etc() {
        return platform == Platform.LINUX ? directory.resolve("etc").resolve(LINUX_NAME) : directory.resolve("etc");
    }

    /**
     * The key folder of the attachments as the rendered settings name it, outside the settings and the data folder: on Linux the
     * path of a real installation ({@code /var/lib/<name>.attachment-keys}), on Windows {@code <home>/attachment-keys}.
     */
    String renderedAttachmentKeys() {
        return platform == Platform.LINUX ? "/var/lib/" + LINUX_NAME + ".attachment-keys"
                : slash(directory.resolve("attachment-keys"));
    }

    /** The directory of the jars of the instance on this host. */
    Path lib() {
        return platform == Platform.LINUX ? directory.resolve("opt").resolve(LINUX_NAME) : directory.resolve("lib");
    }

    /** The arguments of {@code render-deploy} for this instance. */
    List<String> renderArguments(String java, String jdbcUrl, String appAccount, String schema, int mcpPort) {
        List<String> arguments = new ArrayList<>();
        if (platform == Platform.LINUX) {
            arguments.addAll(List.of("--platform=linux", "--root=" + slash(directory), "--name=" + LINUX_NAME));
        } else {
            arguments.addAll(List.of("--platform=windows", "--home=" + slash(directory)));
        }
        arguments.addAll(List.of("--java=" + java, "--jdbc-url=" + jdbcUrl, "--app-account=" + appAccount,
                "--schema=" + schema, "--mcp-port=" + mcpPort));
        return arguments;
    }

    /** The service definition of the MCP server, or of the admin web ({@code <name>-admin}), as rendered. */
    String serviceDefinition(boolean admin) throws IOException {
        String suffix = admin ? "-admin" : "";
        return Files.readString(platform == Platform.LINUX
                ? directory.resolve("etc").resolve("systemd").resolve("system").resolve(LINUX_NAME + suffix + ".service")
                : lib().resolve(WINDOWS_NAME + suffix + ".xml"));
    }

    /**
     * The Java arguments of the MCP server as the service definition has them ({@code -Duser.timezone=UTC -jar <jar>
     * --spring.config.import=...}), with the paths of a real Linux installation mapped to this instance.
     *
     * @throws AssertionError when the definition has no arguments of the server
     */
    List<String> serverArguments() throws IOException {
        return serverArguments(false);
    }

    /** Like {@link #serverArguments()}, for the admin web when {@code admin} is true. */
    List<String> serverArguments(boolean admin) throws IOException {
        String definition = serviceDefinition(admin);
        String line;
        if (platform == Platform.LINUX) {
            line = definition.lines().filter(text -> text.startsWith("ExecStart=")).findFirst()
                    .orElseThrow(() -> new AssertionError("no ExecStart in the unit: " + definition));
            // the Java executable is the first word; the rest are the arguments
            line = line.substring("ExecStart=".length());
            line = line.substring(line.indexOf(' ') + 1);
        } else {
            Matcher arguments = WINDOWS_ARGUMENTS.matcher(definition);
            if (!arguments.find()) {
                throw new AssertionError("the arguments of the MCP service in " + definition);
            }
            line = arguments.group(1);
        }
        List<String> mapped = new ArrayList<>();
        for (String argument : line.split(" ")) {
            if (argument.startsWith("@")) {
                // the argument file names the JAR, as the java launcher reads it
                for (String word : Files.readAllLines(Path.of(map(argument.substring(1))),
                        Charset.forName(System.getProperty("native.encoding")))) {
                    if (!word.startsWith("#")) {
                        mapped.add(map(word.replace("\"", "")));
                    }
                }
            } else {
                mapped.add(map(argument));
            }
        }
        return List.copyOf(mapped);
    }

    private String map(String argument) {
        return platform == Platform.LINUX
                ? argument.replace("/etc/" + LINUX_NAME, slash(etc())).replace("/opt/" + LINUX_NAME, slash(lib()))
                : argument;
    }

    /**
     * Spring property overrides that map the Linux FHS attachment paths ({@code /var/lib/<name>/attachments} and
     * {@code /var/lib/<name>.attachment-keys}) below the temporary {@code --root} so non-root system tests never touch
     * {@code /var/lib} or {@code /etc}. Empty on Windows, where {@code render-deploy --home} already writes paths below
     * the temporary home.
     */
    List<String> attachmentArguments() {
        if (platform != Platform.LINUX) {
            return List.of();
        }
        return List.of(
                "--ledger.attachments.directory=" + slash(directory.resolve("var").resolve("lib").resolve(LINUX_NAME).resolve("attachments")),
                "--ledger.attachments.key-directory="
                        + slash(directory.resolve("var").resolve("lib").resolve(LINUX_NAME + ".attachment-keys")));
    }

    /**
     * The owner's switch of {@code artifact_chunk} ({@code ledger.attachments.transfer.mcp-chunks}, off by default in a real
     * installation): the system tests move bytes through that tool, so the MCP server of a test is started with it on.
     */
    List<String> mcpChunkArguments() {
        return List.of("--ledger.attachments.transfer.mcp-chunks=true");
    }

    static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
