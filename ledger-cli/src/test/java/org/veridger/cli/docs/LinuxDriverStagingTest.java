// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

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

    /** The function that copies the driver, or, in a script without it, a function that does nothing. */
    private static String function(String text) {
        int from = text.indexOf("\n" + FUNCTION + "\n");
        if (from < 0) {
            return "stage_driver() { :; }\n";
        }
        int to = text.indexOf("\n}\n", from + 1);
        return text.substring(from + 1, to + 3);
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
                line(text, "cleanup() {"), line(text, "trap cleanup "), function(text), "DRIVER_JAR=$1", "stage_driver",
                "printf 'STAGED=%s\\n' \"$DRIVER_JAR\"", "printf 'other bytes' > \"$2\"",
                "printf 'CONTENT=%s\\n' \"$(cat \"$DRIVER_JAR\")\"", ""), StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("sh", slash(probe), slash(driver), slash(replaced)).redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "TMPDIR", slash(stageRoot));
        Process process = builder.start();
        String out = process.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
        return new Run(process.exitValue(), out);
    }

    private static List<Path> left(Path stageRoot) throws IOException {
        try (Stream<Path> files = Files.list(stageRoot)) {
            return files.toList();
        }
    }

    @Test
    @DisplayName("I0301-04 install.sh installs the JDBC driver from a copy it made into a new folder of its temporary folder: a driver replaced after the copy (by a process of the user, as the test does) is not the one installed, the installer prints the SHA-256 of the copy, and the copy is gone when the script ends")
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
    @DisplayName("I0301-05 install.sh refuses a JDBC driver that is a symbolic link (a junction where the system has no links for the test), one that is not a regular file and one whose name has a refused character, with exit 1 and the reason, reads nothing through them and leaves no copy")
    void aLinkAnOddFileOrAnOddNameIsRefused(@TempDir Path tmp) throws Exception {
        assumeShell();
        Path secret = Files.createDirectories(tmp.resolve("secret"));
        Path target = Files.writeString(secret.resolve("shadow"), "a file of root", StandardCharsets.US_ASCII);
        Path link = tmp.resolve("link.jar");
        boolean symbolic = makeLink(link, target, secret);
        Path directory = Files.createDirectories(tmp.resolve("folder.jar"));
        Path spaced = Files.writeString(tmp.resolve("my driver.jar"), CHECKED, StandardCharsets.US_ASCII);
        Path stageRoot = Files.createDirectories(tmp.resolve("stage-root"));
        Path unused = tmp.resolve("unused");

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
        if (!symbolic) {
            Files.delete(link);
        }
    }

    @Test
    @DisplayName("I0301-06 install.sh copies the driver right after it has all its options, before any java runs, gives prepare-host, the driver registration and the schema updates only the copy, and removes the copy on exit")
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
        for (String use : List.of("--driver-jar=\"$DRIVER_JAR\"", "drivers/${DRIVER_JAR##*/}", "\"$ETC\" \"$DRIVER_JAR\"")) {
            assertThat(text.indexOf(use)).as(use).isGreaterThan(call);
        }
    }

    /** A symbolic link to the file; where the system gives the test none (Windows without the right), a junction to its folder. */
    private static boolean makeLink(Path link, Path target, Path folder) throws Exception {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException noLink) {
            Process junction = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink /J \"" + link + "\" \"" + folder + "\"")
                    .redirectErrorStream(true).start();
            String made = junction.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
            assertThat(junction.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(junction.exitValue()).as(made).isZero();
            return false;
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
