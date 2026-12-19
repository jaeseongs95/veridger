// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.DirectoryLinks;

/**
 * The JDBC driver that the Linux installer (run as root) installs is the copy it made once, without following a link, into a
 * folder that only root can open; the pieces of the real {@code install.sh} run under {@code sh}, without root.
 */
class LinuxDriverStagingTest {

    private static final String SCRIPT = "deploy/install.sh";
    private static final String FUNCTION = "stage_driver() {";
    private static final String CHECKED = "the driver that was checked";

    private static String text() {
        return Repository.read(SCRIPT).replace("\r\n", "\n");
    }

    private static String line(String text, String start) {
        return text.lines().filter(each -> each.startsWith(start)).findFirst()
                .orElseThrow(() -> new AssertionError(SCRIPT + " has no line that starts with " + start));
    }

    /** The named function of {@code install.sh}, or a stub when absent. */
    private static String function(String text, String header) {
        int from = text.indexOf("\n" + header + "\n");
        if (from < 0) {
            return header + " :; }\n";
        }
        int to = text.indexOf("\n}\n", from + 1);
        return text.substring(from + 1, to + 3);
    }

    /** The function that copies the driver, or, in a script without it, a function that does nothing. */
    private static String function(String text) {
        return function(text, FUNCTION);
    }

    private record Run(int exit, String output) {
    }

    /**
     * The exit routine of the script and its driver function, run on {@code driver}; then a process of the user writes other bytes
     * to {@code replaced}, and the probe shows which file the installer would install and what it holds.
     */
    private static Run run(Path tmp, Path driver, Path replaced, Path stageRoot) throws Exception {
        String text = text();
        Path probe = tmp.resolve("probe.sh");
        Files.writeString(probe, String.join("\n", "set -eu", "TMP_JARS=", "DRIVER_STAGE=", line(text, "die() {"),
                line(text, "cleanup() {"), line(text, "trap cleanup "),
                function(text, "check_no_symlink_ancestors() {"), function(text), "DRIVER_JAR=$1", "stage_driver",
                "printf 'STAGED=%s\\n' \"$DRIVER_JAR\"", "printf 'other bytes' > \"$2\"",
                "printf 'CONTENT=%s\\n' \"$(cat \"$DRIVER_JAR\")\"", ""), StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("sh", slash(probe), slash(driver), slash(replaced)).redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "TMPDIR", slash(stageRoot));
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
        return new Run(process.exitValue(), out);
    }

    private static List<Path> left(Path stageRoot) throws IOException {
        try (Stream<Path> files = Files.list(stageRoot)) {
            return files.toList();
        }
    }

    @Test
    @DisplayName("install.sh installs the JDBC driver from a copy it made into a new folder of its temporary folder: a driver replaced after the copy (by a process of the user, as the test does) is not the one installed, the installer prints the SHA-256 of the copy, and the copy is gone when the script ends")
    void aDriverReplacedAfterTheCopyIsNotTheOneInstalled(@TempDir Path tmp) throws Exception {
        assumeShell();
        Path driver = Files.writeString(tmp.resolve("postgresql-42.7.4.jar"), CHECKED, StandardCharsets.US_ASCII);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(driver)));
        Path stageRoot = Files.createDirectories(tmp.resolve("stage-root"));

        Run run = run(tmp, driver, driver, stageRoot);

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readString(driver)).isEqualTo("other bytes");
        assertThat(run.output()).contains("CONTENT=" + CHECKED)
                .contains("install.sh: the JDBC driver postgresql-42.7.4.jar that is installed has SHA-256 " + hash + ".");
        String staged = run.output().lines().filter(each -> each.startsWith("STAGED=")).findFirst().orElseThrow().substring(7);
        // the shell may write the folder of the test in its own form (/d/... for D:/...): the folder names below it are checked
        assertThat(staged).as("a new folder of the temporary folder").matches(".*/stage-root/[^/]+/postgresql-42[.]7[.]4[.]jar");
        assertThat(left(stageRoot)).as("the copy is removed at the end").isEmpty();
    }

    @Test
    @DisplayName("install.sh refuses a JDBC driver that is a symbolic link (a junction where the system has no links for the test), one that is not a regular file and one whose name has a refused character, with exit 1 and the reason, reads nothing through them and leaves no copy")
    void aLinkAnOddFileOrAnOddNameIsRefused(@TempDir Path tmp) throws Exception {
        assumeShell();
        Path secret = Files.createDirectories(tmp.resolve("secret"));
        Path target = Files.writeString(secret.resolve("shadow"), "a file of root", StandardCharsets.US_ASCII);
        Path link = tmp.resolve("link.jar");
        makeLink(link, target, secret);
        Path directory = Files.createDirectories(tmp.resolve("folder.jar"));
        Path spaced = Files.writeString(tmp.resolve("my driver.jar"), CHECKED, StandardCharsets.US_ASCII);
        Path stageRoot = Files.createDirectories(tmp.resolve("stage-root"));
        Path unused = tmp.resolve("unused");

        try {
            List<String> problems = new ArrayList<>();
            record Case(Path driver, String reason) {
            }
            for (Case each : List.of(new Case(link, "the JDBC driver jar is a symbolic link"),
                    new Case(directory, "the JDBC driver jar is not a regular file"),
                    new Case(spaced, "the name of the JDBC driver jar has a character that is refused"))) {
                Run run = run(tmp, each.driver(), unused, stageRoot);
                assertThat(run.exit()).as(each.driver() + ": " + run.output()).isEqualTo(1);
                assertThat(run.output()).as(each.driver().toString()).contains("install.sh: " + each.reason())
                        .doesNotContain("CONTENT=").doesNotContain("a file of root");
                problems.addAll(left(stageRoot).stream().map(Path::toString).toList());
            }
            assertThat(problems).as("no copy is left").isEmpty();
            assertThat(unused).doesNotExist();
        } finally {
            Files.deleteIfExists(link);
        }
    }

    @Test
    @DisplayName("install.sh copies the driver right after it has all its options, before any java runs, gives prepare-host, the driver registration and the schema updates only the copy, and removes the copy on exit")
    void everyUseOfTheDriverIsTheCopy() {
        String text = text();
        int call = text.indexOf("\nstage_driver\n");
        assertThat(call).as("the copy is made").isPositive();
        assertThat(call).isGreaterThan(text.indexOf("an option is missing: see the header of this file"))
                .isLessThan(text.indexOf("install-default instance-name)")).isLessThan(text.indexOf(" prepare-host "));
        assertThat(text.indexOf("\"$JAVA\" $JVM_OPTS -jar \"$JARS/")).as("no jar runs before the copy").isGreaterThan(call);
        assertThat(function(text)).contains("mktemp -d", "umask 077", "cp -R -P -- \"$DRIVER_JAR\"", "[ ! -L \"$DRIVER_JAR\" ]",
                "DRIVER_JAR=$DRIVER_STAGE/$driver_name");
        assertThat(line(text, "cleanup() {")).contains("rm -rf \"$DRIVER_STAGE\"");
        for (String use : List.of("--driver-jar=\"$DRIVER_JAR\"", "drivers/${DRIVER_JAR##*/}",
                "host-update provision --lib=\"$LIB\" --etc=\"$ETC\" --driver-jar=\"$DRIVER_JAR\"")) {
            assertThat(text.indexOf(use)).as(use).isGreaterThan(call);
        }
    }

    @Test
    @DisplayName("INS-059 install.sh stages local --jars and host updater into a umask 077 root-only temp directory without following symlinks, checks symlink ancestors, and runs every java -jar and updater install solely from the staged copy")
    void ins059_installShStagesLocalJarsAndRejectsSymlinkAncestors() {
        String text = text();
        String stageLocal = function(text, "stage_local_release() {");
        String ancestorCheck = function(text, "check_no_symlink_ancestors() {");

        assertThat(ancestorCheck).contains("[ ! -L \"$cur\" ]", "dirname -- \"$cur\"");
        assertThat(stageLocal).contains("check_no_symlink_ancestors \"$JARS\"",
                "TMP_JARS=$(umask 077 && mktemp -d)",
                "cp -R -P -- \"$JARS/$asset\" \"$TMP_JARS/$asset\"",
                "verify_release_signature \"$TMP_JARS/SHA256SUMS\" \"$TMP_JARS/SHA256SUMS.sig\"",
                "JARS=$TMP_JARS");
        assertThat(function(text)).contains("check_no_symlink_ancestors \"$DRIVER_JAR\"");
        assertThat(text).contains("if [ -n \"$JARS\" ]; then stage_local_release; else download_release_jars; fi")
                .doesNotContain("verify_local_release")
                .contains("TMP_JARS=$(umask 077 && mktemp -d)");
        int callStage = text.indexOf("if [ -n \"$JARS\" ]; then stage_local_release;");
        assertThat(callStage).isPositive();
        assertThat(text.indexOf("\"$JAVA\" $JVM_OPTS -jar \"$JARS/")).isGreaterThan(callStage);
        int updaterBlock = text.indexOf("UPDATER_SRC=");
        assertThat(updaterBlock).isGreaterThan(callStage);
        assertThat(text.substring(updaterBlock)).doesNotContain("$SCRIPT_DIR/veridger-updater.sh");
    }

    @Test
    @DisplayName("INS-060 stage_local_release and stage_driver isolate local jars/updater from post-staging swaps and reject ancestor symlinks or symlinked jars under sh")
    void ins060_stageLocalReleaseIsolatesJarsAndRejectsAncestorSymlinks(@TempDir Path tmp) throws Exception {
        assumeShell();
        String text = text();
        Path stageRoot = Files.createDirectories(tmp.resolve("stage-root"));
        Path jarsDir = Files.createDirectories(tmp.resolve("jars"));
        Files.writeString(jarsDir.resolve("ledger-cli.jar"), "checked-cli", StandardCharsets.US_ASCII);
        Files.writeString(jarsDir.resolve("ledger-mcp-server.jar"), "checked-mcp", StandardCharsets.US_ASCII);
        Files.writeString(jarsDir.resolve("ledger-admin-web.jar"), "checked-admin", StandardCharsets.US_ASCII);
        Files.writeString(jarsDir.resolve("veridger-updater.sh"), "#!/bin/sh\necho checked-updater\n", StandardCharsets.US_ASCII);

        Path probe = tmp.resolve("stage-local-probe.sh");
        Files.writeString(probe, String.join("\n",
                "set -eu",
                "TMP_JARS=",
                "DRIVER_STAGE=",
                "VERSION=v15.0.0",
                "VERSION_GIVEN=",
                "SCRIPT_DIR=" + slash(Files.createDirectories(tmp.resolve("script-dir"))),
                line(text, "die() {"),
                line(text, "cleanup() {"),
                line(text, "trap cleanup "),
                function(text, "verify_sha256_entry() {"),
                function(text, "verify_release_signature() {"),
                function(text, "verify_release_version() {"),
                function(text, "check_no_symlink_ancestors() {"),
                function(text, "stage_local_release() {"),
                "JARS=$1",
                "stage_local_release",
                "printf 'STAGED_JARS=%s\\n' \"$JARS\"",
                "printf 'swapped-cli' > \"$1/ledger-cli.jar\"",
                "printf 'swapped-updater' > \"$1/veridger-updater.sh\"",
                "printf 'CLI=%s\\n' \"$(cat \"$JARS/ledger-cli.jar\")\"",
                "printf 'UPD=%s\\n' \"$(cat \"$JARS/veridger-updater.sh\")\"",
                ""), StandardCharsets.UTF_8);

        ProcessBuilder builder = new ProcessBuilder("sh", slash(probe), slash(jarsDir)).redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "TMPDIR", slash(stageRoot));
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();

        assertThat(process.exitValue()).as(out).isZero();
        assertThat(Files.readString(jarsDir.resolve("ledger-cli.jar"))).isEqualTo("swapped-cli");
        assertThat(out).contains("CLI=checked-cli", "echo checked-updater")
                .doesNotContain("swapped-cli", "swapped-updater");
        assertThat(left(stageRoot)).as("staged jars folder is cleaned on exit").isEmpty();

        // Ancestor symlink/junction check for both stage_local_release and stage_driver
        Path realBase = Files.createDirectories(tmp.resolve("real-base"));
        Path realSubJars = Files.createDirectories(realBase.resolve("sub/jars"));
        Files.writeString(realSubJars.resolve("ledger-cli.jar"), "cli", StandardCharsets.US_ASCII);
        Files.writeString(realSubJars.resolve("ledger-mcp-server.jar"), "mcp", StandardCharsets.US_ASCII);
        Files.writeString(realSubJars.resolve("ledger-admin-web.jar"), "admin", StandardCharsets.US_ASCII);
        Path realDriver = Files.writeString(realBase.resolve("sub/postgresql-42.7.4.jar"), CHECKED, StandardCharsets.US_ASCII);
        Path ancestorLink = tmp.resolve("ancestor-link");
        DirectoryLinks.createDirectoryLink(ancestorLink, realBase);
        try {
            ProcessBuilder juncJars = new ProcessBuilder("sh", slash(probe), slash(ancestorLink.resolve("sub/jars")))
                    .redirectErrorStream(true);
            ChildEnvironment.put(juncJars.environment(), "TMPDIR", slash(stageRoot));
            Process juncProc = juncJars.start();
            String juncOut;
            try (BufferedReader juncProcReader = juncProc.inputReader(StandardCharsets.UTF_8)) {
                juncOut = juncProcReader.lines().collect(Collectors.joining("\n"));
            }
            assertThat(juncProc.waitFor(60, TimeUnit.SECONDS)).as(juncOut).isTrue();
            assertThat(juncProc.exitValue()).as(juncOut).isEqualTo(1);
            assertThat(juncOut).contains("crosses a symbolic link").doesNotContain("STAGED_JARS=");
            assertThat(left(stageRoot)).isEmpty();

            Run driverAncestor = run(tmp, ancestorLink.resolve("sub/postgresql-42.7.4.jar"), tmp.resolve("unused2"), stageRoot);
            assertThat(driverAncestor.exit()).as(driverAncestor.output()).isEqualTo(1);
            assertThat(driverAncestor.output()).contains("crosses a symbolic link").doesNotContain("CONTENT=");
            assertThat(left(stageRoot)).isEmpty();
            assertThat(realDriver).isRegularFile();
        } finally {
            Files.deleteIfExists(ancestorLink);
        }
    }

    /** A symbolic link to the file; where the system gives the test none (Windows without the right), a directory link to its folder. */
    private static void makeLink(Path link, Path target, Path folder) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException noLink) {
            DirectoryLinks.createDirectoryLink(link, folder);
        }
    }

    private static void assumeShell() throws Exception {
        try {
            Process probe = new ProcessBuilder("sh", "-c", "exit 0").start();
            assertThat(probe.waitFor(20, TimeUnit.SECONDS)).isTrue();
        } catch (IOException noShell) {
            Assumptions.abort("needs a POSIX sh");
        }
    }

    private static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
