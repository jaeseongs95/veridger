// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * REH4-OPT-01 (the command {@code render-deploy --root} for one public name, the exit code and the files) and SEC-011 (what the
 * rendered unit and settings files may hold). The renderer itself is {@code DeployRendererTest} and {@code SingleHostTest}.
 */
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class RenderDeployRowsTest {

    private static final String[] LINUX = { "--java=/usr/lib/jvm/java-25/bin/java",
            "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app" };

    /**
     * A string of 32 or more hexadecimal characters, or of base64 (or base64url) characters with a digit and both cases. Every
     * quantifier is possessive and the three looks ahead skip only the characters that are not the kind they look for, so that no
     * character is read twice: the first digit is reached over the characters that are no digit, and so on. The strings that
     * match are those of the pattern before ({@code [A-Za-z0-9+/_-]*[0-9]} and the like), because what a quantifier would give
     * back is always followed by a character of its own set, and a look ahead refuses that.
     */
    private static final Pattern TOKEN_LIKE = Pattern.compile(
            "(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}+(?![0-9A-Fa-f])"
                    + "|(?<![A-Za-z0-9+/=_-])(?=[A-Za-z+/_-]*+[0-9])(?=[0-9a-z+/_-]*+[A-Z])(?=[0-9A-Z+/_-]*+[a-z])"
                    + "[A-Za-z0-9+/_-]{32,}+={0,2}+(?![A-Za-z0-9+/=_-])");
    /** A JDBC URL or a DSN with the password in it, or a setting named password that has a value. */
    private static final Pattern DSN_WITH_PASSWORD = Pattern.compile(
            "(?i)jdbc:[a-z0-9]+:(//)?[^\\s'\"]*[?&;](password|pwd)=|://[^/\\s:@'\"]+:[^/\\s@'\"]+@|\\bpassword\\s*[:=]\\s*[^\\s#'\"]+");

    @TempDir
    Path tmp;

    private Outcome render(Cli cli, Path root, String... more) {
        java.util.ArrayList<String> args = new java.util.ArrayList<>(List.of("render-deploy"));
        args.addAll(List.of(LINUX));
        args.addAll(List.of(more));
        args.add("--root=" + root);
        return cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), args.toArray(String[]::new));
    }

    private static List<Path> files(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static String text(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("REH4-OPT-01: render-deploy --root with --mcp-host=mcp.example.org and no --admin-host exits 0: mcp.yaml allows the loopback names and the name, admin.yaml the loopback names only, the units are those of a run without the option, and no site is written (an option of a site is refused)")
    void reh4Opt01_oneNameWithoutAnAdminName(Cli cli) throws IOException {
        Path plain = tmp.resolve("plain");
        Path named = tmp.resolve("named");

        Outcome without = render(cli, plain);
        Outcome with = render(cli, named, "--mcp-host=mcp.example.org");

        assertThat(without.exitCode()).isZero();
        assertThat(with.exitCode()).isZero();
        assertThat(with.failure()).isNull();
        String loopback = "    allowed-hosts:\n      - '127.0.0.1'\n      - 'localhost'\n";
        assertThat(text(named.resolve("etc/veridger/mcp.yaml"))).contains(loopback + "      - 'mcp.example.org'\n");
        assertThat(text(named.resolve("etc/veridger/admin.yaml"))).contains(loopback).doesNotContain("mcp.example.org");
        // the units do not change, and nothing but the two units and the three settings files is written: no site
        for (String unit : List.of("etc/systemd/system/veridger.service", "etc/systemd/system/veridger-admin.service")) {
            assertThat(text(named.resolve(unit))).as(unit).isEqualTo(text(plain.resolve(unit)));
        }
        assertThat(files(named).stream().map(path -> named.relativize(path).toString().replace('\\', '/'))).containsExactly(
                "etc/systemd/system/veridger-admin.service", "etc/systemd/system/veridger.service",
                "etc/veridger/admin.yaml", "etc/veridger/application.yaml", "etc/veridger/mcp.yaml");
        // the option of an own certificate and a site is no option of the command any more
        Outcome site = render(cli, tmp.resolve("site"), "--mcp-host=mcp.example.org", "--nginx-conf=/etc/nginx/conf.d/veridger.conf");
        assertThat(site.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(site.code()).contains(ErrorCode.UNKNOWN_OPTION);
        assertThat(tmp.resolve("site")).doesNotExist();
    }

    private static Map<String, String> linuxServer() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.JAVA, "/usr/lib/jvm/java-25/bin/java");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://db.example.org:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        values.put(DeployOptions.SCHEMA, "ledger");
        values.put(DeployOptions.MCP_HOST, "mcp.example.org");
        values.put(DeployOptions.ADMIN_HOST, "admin.example.org");
        return values;
    }

    private static Map<String, String> personalPc() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.PLATFORM, "windows");
        values.put(DeployOptions.HOME, "C:/ProgramData/veridger");
        values.put(DeployOptions.JAVA, "C:/Program Files/Java/jdk-25/bin/java.exe");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://localhost:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        return values;
    }

    private static boolean looksLikeASecret(String content) {
        return TOKEN_LIKE.matcher(content).find() || DSN_WITH_PASSWORD.matcher(content).find();
    }

    @Test
    @DisplayName("SEC-011: no unit or service definition and no settings file that render-deploy writes (a Linux server, a personal PC) holds a secret-looking literal: no string of 32 or more hexadecimal or base64 characters and no DSN with a password; the scan finds a planted one and keeps its borders (31 characters, a missing kind of character, three padding characters) and reads long runs in one pass")
    void sec011_theRenderedFilesHoldNoSecret() {
        List<RenderedFile> linux = DeployTestBeans.render(linuxServer());
        List<RenderedFile> windows = DeployTestBeans.render(personalPc());
        List<RenderedFile> files = Stream.concat(linux.stream(), windows.stream()).toList();

        assertThat(linux).isNotEmpty();
        assertThat(windows).isNotEmpty();
        for (RenderedFile file : files) {
            assertThat(looksLikeASecret(file.content())).as("%s:%n%s", file.path(), file.content()).isFalse();
        }
        // the scan is no empty check: it sees a token, a hexadecimal string and a DSN with a password
        for (String planted : List.of("token: " + "Ab3".repeat(15), "key=" + "0123456789abcdef".repeat(2),
                "url: jdbc:postgresql://db/ledger?user=a&password=x1", "jdbc:postgresql://user:secret@db/ledger",
                "password: hunter2")) {
            assertThat(looksLikeASecret(planted)).as(planted).isTrue();
        }
        // the borders of the scan: 32 characters are a secret and 31 are not, a base64 string needs a digit, an upper and a
        // lower case letter, the padding is at most two characters, a hexadecimal string may be followed by a letter
        String hex = "0123456789abcdef".repeat(2);
        String base64 = "Gh7".repeat(10) + "Gh";
        for (String secret : List.of(hex, hex + "g", "key: " + hex + "\n", base64, base64 + "=", base64 + "==",
                "x " + base64 + "\n", "Gh7-".repeat(8), "Gh7+".repeat(8), "Gh7/".repeat(8), "Gh7_".repeat(8))) {
            assertThat(TOKEN_LIKE.matcher(secret).find()).as(secret).isTrue();
        }
        for (String other : List.of(hex.substring(1), base64.substring(1), "Ghk".repeat(10) + "Gh", "gh7".repeat(10) + "gh",
                "GH7".repeat(10) + "GH", base64 + "===", base64 + "=a", "Gh7 ".repeat(8), "", "=".repeat(40))) {
            assertThat(TOKEN_LIKE.matcher(other).find()).as(other).isFalse();
        }
        // long runs, one with no digit, one with no upper and one with no lower case letter, and many that are one character
        // short, are read in one pass
        String noDigit = "Gh".repeat(100_000);
        String noUpper = "gh7".repeat(100_000);
        String noLower = "GH7".repeat(100_000);
        String longSecret = "Gh7".repeat(100_000) + "==";
        String shortRuns = (hex.substring(1) + " ").repeat(20_000);
        String hexThenLetter = "0123456789abcdef".repeat(10_000) + "g";
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            assertThat(TOKEN_LIKE.matcher(noDigit).find()).isFalse();
            assertThat(TOKEN_LIKE.matcher(noUpper).find()).isFalse();
            assertThat(TOKEN_LIKE.matcher(noLower).find()).isFalse();
            assertThat(TOKEN_LIKE.matcher(longSecret).find()).isTrue();
            assertThat(TOKEN_LIKE.matcher(shortRuns).find()).isFalse();
            assertThat(TOKEN_LIKE.matcher(hexThenLetter).find()).isTrue();
        });
    }
}
