// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;
import org.veridger.testing.ShellBatch;

/**
 * / the install and update scripts pin the version of the release they belong to, verify the SSH signature
 * of {@code SHA256SUMS} before they use a hash of it, and read the release that the signed file names in its first line
 * ({@code # veridger-release vX.Y.Z}). The test makes its own keys and signatures with {@code ssh-keygen} (a test is skipped
 * where there is none), and it never replaces the pinned key through the environment or an option, because the scripts have
 * no such way: it runs a copy of a script whose pinned key line is the key of the test, or it runs the function of the script
 * on its own. None of the tests runs a script with the profile of the user: every run has a HOME of its own, and the
 * programs that would write into it (python3) are shell functions of the copy.
 *
 * <p>The PowerShell parts run in one Windows PowerShell of the class ({@link ShellBatch}), and the two key pairs are
 * made once for the class: the tests read the keys and never change them.
 */
class ReleaseSignatureScriptsTest {

    private static final String PINNED_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr"
            + " veridger-release-signing";

    @TempDir
    static Path classTmp;

    @RegisterExtension
    static final ShellBatch POWER_SHELL = ShellBatch.powerShell();

    private static Keys classKeys;
    private static final String FINGERPRINT = "SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk";
    private static final String NAMESPACE = "veridger-release";
    private static final String GITHUB = "https://github.com/jaeseongs95/veridger/releases/";
    private static final List<String> SHELL = List.of("deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh");
    private static final List<String> CMD = List.of("deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd");
    private static final String ATTESTATION = "{\"hookSpecificOutput\":{\"updatedInput\":{\"_hostAttestation\":"
            + "\"ala5.MTUuMC4w.Y2xhdWRlOmluc3RhbGwtc21va2U.AAAA\"}}}";

    // ---- the pinned version -------------------------------------------------------------------------------------------

    private static String rootVersion() {
        Matcher m = Pattern.compile("(?m)^version = \"([0-9]+\\.[0-9]+\\.[0-9]+)\"$").matcher(Repository.read("build.gradle.kts"));
        assertThat(m.find()).as("version of build.gradle.kts").isTrue();
        return m.group(1);
    }

    private static String tag() {
        return "v" + rootVersion();
    }

    /** The first match of the pattern in a script: its first valid assignment. */
    private static String first(String script, String regex) {
        Matcher m = Pattern.compile(regex).matcher(Repository.read(script));
        assertThat(m.find()).as("%s: %s", script, regex).isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("REL-01 the four installers default to the release they belong to, the version of the root build, and not to latest, in their first valid assignment and in every usage text: a release branch that changes the version and not the scripts fails here")
    void rel01_installersPinTheVersionOfTheRelease() {
        String tag = tag();
        assertThat(first("deploy/install.sh", "(?m)^VERSION=(\\S*)$")).isEqualTo(tag);
        assertThat(first("deploy/install-hook.sh", "(?m)^VERSION=(\\S*)$")).isEqualTo(tag);
        assertThat(first("deploy/install.cmd", "(?m)^if \"%VI_VER%\"==\"\" set \"VI_VER=([^\"]*)\"")).isEqualTo(tag);
        assertThat(first("deploy/install-hook.cmd", "(?m)^set \"VH_VER=([^\"]*)\"")).isEqualTo(tag);
        // the usage texts name a version as an example: the one of the release
        Pattern example = Pattern.compile("latest\\|(v[0-9]+\\.[0-9]+\\.[0-9]+)|(v[0-9]+\\.[0-9]+\\.[0-9]+)\\|latest");
        for (String script : List.of("deploy/install.sh", "deploy/install-hook.sh", "deploy/install.cmd", "deploy/install-hook.cmd")) {
            Matcher m = example.matcher(Repository.read(script));
            int found = 0;
            while (m.find()) {
                found++;
                assertThat(m.group(1) != null ? m.group(1) : m.group(2)).as("usage text of %s", script).isEqualTo(tag);
            }
            assertThat(found).as("%s has a usage text with a version", script).isPositive();
        }
        // the workflow compares the tag it publishes with the four defaults
        String workflow = Repository.read(".github/workflows/release-publish.yml");
        assertThat(workflow).contains("grep -qxF \"VERSION=$TAG\" deploy/install.sh", "grep -qxF \"VERSION=$TAG\" deploy/install-hook.sh",
                "VI_VER=$TAG", "deploy/install.cmd", "VH_VER=$TAG", "deploy/install-hook.cmd");
        // dynamic MIN_HOOK_VERSION, Python SDK_VERSION, and template fallback alignment with build version
        String version = tag.substring(1);
        String expectedMinHook = version.substring(0, version.indexOf('.')) + ".0.0";
        assertThat(org.veridger.domain.workrule.WorkRuleText.MIN_HOOK_VERSION).isEqualTo(expectedMinHook);
        assertThat(Repository.read("adapters/pytest/veridger_sdk.py"))
                .contains("SDK_VERSION = \"" + version + "\"");
        assertThat(Repository.read("ledger-admin-web/src/main/resources/templates/fragments.html"))
                .doesNotContain("minWorkRuleHookVersion ?:");
        // installer safety invariants: no OS-name branching, no empty catch, atomic JSON writes, quoted systemd ExecStart
        String hookSh = Repository.read("deploy/install-hook.sh");
        assertThat(hookSh).doesNotContain("uname -s").contains("command -v launchctl", "command -v systemctl",
                "os.replace(", "expected top-level JSON object");
        String hookCmd = Repository.read("deploy/install-hook.cmd");
        assertThat(hookCmd).doesNotContain("catch {}", "catch { }")
                .contains("Write-JsonAtomic", "expected top-level JSON object", "Contains('%')",
                        "$releaseTag.TrimStart('v')");
        String installCmd = Repository.read("deploy/install.cmd");
        assertThat(installCmd).contains("if not defined MCPPORT", "failed to write updater metadata");
        assertThat(Repository.read("deploy/install.sh")).contains("systemd_quote");
    }

    // ---- the pinned key ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("REL-02 every script, the Java verifier and the guides pin the same release key, one literal per script, with no option, environment variable or flag that replaces or skips the check, and the old key is nowhere")
    void rel02_oneKeyEverywhereAndNoWayAround() {
        Pattern shellKey = Pattern.compile("(?m)^RELEASE_SIGNING_KEY='(ssh-ed25519 [A-Za-z0-9+/=]+ veridger-release-signing)'$");
        for (String script : SHELL) {
            Matcher m = shellKey.matcher(Repository.read(script));
            assertThat(m.find()).as(script).isTrue();
            assertThat(m.group(1)).as(script).isEqualTo(PINNED_KEY);
            assertThat(m.find()).as("%s pins exactly one key", script).isFalse();
        }
        Pattern cmdKey = Pattern.compile("(?m)^\\$releaseSigningKey = '(ssh-ed25519 [A-Za-z0-9+/=]+ veridger-release-signing)'\r?$");
        for (String script : CMD) {
            Matcher m = cmdKey.matcher(Repository.read(script));
            assertThat(m.find()).as(script).isTrue();
            assertThat(m.group(1)).as(script).isEqualTo(PINNED_KEY);
            assertThat(m.find()).as("%s pins exactly one key", script).isFalse();
        }
        String java = Repository.read("ledger-admin-web/src/main/java/org/veridger/admin/update/ReleaseSignatureVerifier.java");
        assertThat(java).contains(PINNED_KEY.split(" ")[1]).contains(FINGERPRINT).contains("veridger-release-signing");
        for (String script : List.of("deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh", "deploy/install.cmd",
                "deploy/install-hook.cmd", "deploy/veridger-updater.cmd")) {
            String text = Repository.read(script);
            assertThat(text).as(script).contains(FINGERPRINT).contains("-n veridger-release")
                    .doesNotContainIgnoringCase("skip-verify").doesNotContainIgnoringCase("--insecure")
                    .doesNotContainIgnoringCase("no-verify").doesNotContainIgnoringCase("ignore-signature")
                    .doesNotContain("${RELEASE_SIGNING_KEY:-").doesNotContain("$env:RELEASE_SIGNING_KEY");
        }
        for (Language language : Language.values()) {
            assertThat(Repository.read(language == Language.EN ? "docs/installation.md" : "docs/installation.ko.md"))
                    .as(language.name()).contains(PINNED_KEY).contains(FINGERPRINT);
        }
        // the key that was replaced (its private half was destroyed) is in no file of the working tree that the test reads
        String replaced = "AAAAC3NzaC1lZDI1NTE5AAAAI" + new StringBuilder("DmEcePXwM").reverse();
        String replacedFingerprint = new StringBuilder("C44hWKnKvLxMvPMK").reverse().toString();
        for (String file : List.of("deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh", "deploy/install.cmd",
                "deploy/install-hook.cmd", "deploy/veridger-updater.cmd", "docs/installation.md", "docs/installation.ko.md",
                "ledger-admin-web/src/main/java/org/veridger/admin/update/ReleaseSignatureVerifier.java")) {
            assertThat(Repository.read(file)).as(file).doesNotContain(replaced).doesNotContain(replacedFingerprint);
        }
    }

    @Test
    @DisplayName("REL-03 each script verifies the signature, then the release that the signed file names, before it reads a digest of SHA256SUMS or downloads a jar, and a failed check stops it")
    void rel03_signatureComesBeforeTheDigests() {
        String download = "curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 ";
        assertBefore("deploy/install.sh", "reason=$(verify_release_signature \"$TMP_JARS/SHA256SUMS\"",
                "release_tag=$(verify_release_version \"$TMP_JARS/SHA256SUMS\" \"$VERSION\")");
        assertBefore("deploy/install.sh", "release_tag=$(verify_release_version \"$TMP_JARS/SHA256SUMS\"", download + "\"$BASE_URL/$asset\"");
        assertBefore("deploy/install-hook.sh", "reason=$(verify_release_signature \"$TMP_DIR/SHA256SUMS\"",
                "release_tag=$(verify_release_version \"$TMP_DIR/SHA256SUMS\" \"$VERSION\")");
        assertBefore("deploy/install-hook.sh", "release_tag=$(verify_release_version \"$TMP_DIR/SHA256SUMS\"", download + "\"$BASE_URL/$f\"");
        assertBefore("deploy/veridger-updater.sh", "reason=$(verify_release_signature \"$WORK/SHA256SUMS\"",
                "reason=$(verify_release_version \"$WORK/SHA256SUMS\" \"v$TARGET_VER\")");
        assertBefore("deploy/veridger-updater.sh", "reason=$(verify_release_version \"$WORK/SHA256SUMS\"", "manifest_hash=$(lookup_manifest_hash");
        assertBefore("deploy/install.cmd", "Test-ReleaseSignature (Join-Path $dir 'SHA256SUMS')",
                "Test-ReleaseVersion (Join-Path $dir 'SHA256SUMS') $ver");
        assertBefore("deploy/install.cmd", "Test-ReleaseVersion (Join-Path $dir 'SHA256SUMS') $ver", "foreach ($f in $serverJars) { Invoke-HttpsDownload");
        assertBefore("deploy/install-hook.cmd", "Test-ReleaseSignature (Join-Path $tmp 'SHA256SUMS')",
                "Test-ReleaseVersion (Join-Path $tmp 'SHA256SUMS') $ver");
        assertBefore("deploy/install-hook.cmd", "Test-ReleaseVersion (Join-Path $tmp 'SHA256SUMS') $ver", "Test-Sha256Entries (Join-Path $tmp 'SHA256SUMS')");
        assertBefore("deploy/veridger-updater.cmd", "Test-ReleaseSignature $sumsFile $sigFile", "Test-ReleaseVersion $sumsFile ('v' + $targetVer)");
        assertBefore("deploy/veridger-updater.cmd", "Test-ReleaseVersion $sumsFile ('v' + $targetVer)", "foreach ($l in Get-Content -LiteralPath $sumsFile)");
        for (String script : List.of("deploy/install.sh", "deploy/install-hook.sh")) {
            assertThat(Repository.read(script)).as(script)
                    .contains("|| die \"$reason\"", "|| die \"$release_tag\"", "|| die \"failed to download SHA256SUMS.sig");
        }
        assertThat(Repository.read("deploy/veridger-updater.sh")).contains("|| fail_and_cleanup \"$TARGET_VER\" \"$reason\"");
        // the host updater does not install itself: a new updater comes with the installer (see the guide)
        assertThat(Repository.read("deploy/veridger-updater.sh")).doesNotContain("veridger-updater.sh.new");
    }

    private static void assertBefore(String script, String first, String second) {
        String text = Repository.read(script);
        int a = text.indexOf(first);
        int b = text.indexOf(second);
        assertThat(a).as("%s: %s", script, first).isNotNegative();
        assertThat(b).as("%s: %s", script, second).isNotNegative();
        assertThat(a).as("%s: %s before %s", script, first, second).isLessThan(b);
    }

    // ---- the functions of the shell scripts -----------------------------------------------------------------------

    /** The text of verify_release_signature and verify_release_version of a script. */
    private static String shellFunctions(String script) {
        String text = Repository.read(script);
        int start = text.indexOf("\nverify_release_signature() {");
        int versionStart = text.indexOf("\nverify_release_version() {");
        int end = text.indexOf("\n}\n", versionStart);
        assertThat(start).as("function in " + script).isPositive();
        assertThat(versionStart).as("version function in " + script).isGreaterThan(start);
        return text.substring(start + 1, end + 3);
    }

    private static String harness(String key, String functions) {
        return "RELEASE_SIGNING_KEY='" + key + "'\n" + functions
                + "case $1 in\n"
                + "  sig) reason=$(verify_release_signature \"$2\" \"$3\") && echo PASS || { echo \"FAIL:$reason\"; exit 1; } ;;\n"
                + "  nopath) PATH=/nonexistent; reason=$(verify_release_signature \"$2\" \"$3\") && echo PASS || { echo \"FAIL:$reason\"; exit 1; } ;;\n"
                + "  version) reason=$(verify_release_version \"$2\" \"$3\") && echo \"PASS:$reason\" || { echo \"FAIL:$reason\"; exit 1; } ;;\n"
                + "esac\n";
    }

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh" })
    @DisplayName("REL-04 verify_release_signature of each shell script accepts the signature of the pinned key and refuses no signature, an empty or forged one, the key or namespace of another, a changed manifest, a PATH with a ssh-keygen that says yes, and a host without ssh-keygen; the root scripts take ssh-keygen from /usr/bin or /bin only")
    void rel04_shellFunctionMatrix(String script, @TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.ofClass(tools);
        Path sums = tmp.resolve("SHA256SUMS");
        Files.writeString(sums, "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\n");
        Path good = tools.sign(keys.a, NAMESPACE, sums, tmp.resolve("good.sig"));
        Path otherKey = tools.sign(keys.b, NAMESPACE, sums, tmp.resolve("other-key.sig"));
        Path otherNamespace = tools.sign(keys.a, "other-namespace", sums, tmp.resolve("other-ns.sig"));
        Path empty = Files.write(tmp.resolve("empty.sig"), new byte[0]);
        Path forged = forge(good, tmp.resolve("forged.sig"));
        Path changed = Files.writeString(tmp.resolve("changed"), Files.readString(sums).replace('1', '2'));

        String functions = shellFunctions(script);
        Path harness = Files.writeString(tmp.resolve("harness.sh"), harness(keys.aPublic, functions));

        assertThat(shell(tools, harness, tmp, Map.of(), "sig", sums, good)).isEqualTo("0 PASS");
        assertThat(shell(tools, harness, tmp, Map.of(), "sig", sums, tmp.resolve("missing.sig"))).startsWith("1 FAIL:the release is not signed");
        assertThat(shell(tools, harness, tmp, Map.of(), "sig", sums, empty)).startsWith("1 FAIL:the release is not signed");
        for (Path bad : List.of(forged, otherKey, otherNamespace)) {
            String out = shell(tools, harness, tmp, Map.of(), "sig", sums, bad);
            assertThat(out).as(bad.getFileName().toString())
                    .startsWith("1 FAIL:the signature of SHA256SUMS is not valid for the Veridger release key");
            // the first line of what ssh-keygen said and the version it needs are in the reason
            assertThat(out).as(bad.getFileName().toString()).contains("(ssh-keygen said: ").contains("OpenSSH 8.0 or newer is required)");
        }
        assertThat(shell(tools, harness, tmp, Map.of(), "sig", changed, good))
                .startsWith("1 FAIL:the signature of SHA256SUMS is not valid for the Veridger release key");

        // a ssh-keygen on the PATH that says yes to everything: it is not asked, the real one refuses the forged signature
        Path shim = Files.createDirectories(tmp.resolve("shim"));
        Files.writeString(shim.resolve("ssh-keygen"), "#!/bin/sh\nexit 0\n");
        assertThat(shim.resolve("ssh-keygen").toFile().setExecutable(true)).isTrue();
        assertThat(shell(tools, harness, tmp, Map.of("PATH", shim + File.pathSeparator + System.getenv("PATH")), "sig", sums, forged))
                .startsWith("1 FAIL:the signature of SHA256SUMS is not valid");

        // no ssh-keygen at the fixed places: the root scripts stop; the hook installer of a user falls back to the PATH
        Path noFixed = Files.writeString(tmp.resolve("harness-nofixed.sh"), harness(keys.aPublic,
                functions.replace("/usr/bin/ssh-keygen /bin/ssh-keygen", "/nonexistent/a /nonexistent/b")));
        String fallback = shell(tools, noFixed, tmp, Map.of(), "sig", sums, good);
        if (script.endsWith("install-hook.sh")) {
            assertThat(fallback).isEqualTo("0 PASS");
            assertThat(shell(tools, noFixed, tmp, Map.of(), "nopath", sums, good))
                    .startsWith("1 FAIL:ssh-keygen (OpenSSH 8.0 or newer) is required");
        } else {
            assertThat(fallback).startsWith("1 FAIL:ssh-keygen (OpenSSH 8.0 or newer) was not found in /usr/bin or /bin");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh" })
    @DisplayName("REL-04b verify_release_version of each shell script accepts the expected tag (also with CR LF) and, for latest, any release, and refuses another tag, no line, a changed line, a line that is not the first, and a missing file")
    void rel04b_shellVersionLine(String script, @TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Path harness = Files.writeString(tmp.resolve("harness.sh"), harness("ssh-ed25519 AAAA test", shellFunctions(script)));
        Map<String, String> manifests = shellVersionManifests();
        Map<String, Path> files = manifestFiles(tmp, manifests);
        assertThat(version(tools, harness, tmp, files.get("good"), "v11.0.0")).isEqualTo("0 PASS:v11.0.0");
        assertThat(version(tools, harness, tmp, files.get("crlf"), "v11.0.0")).isEqualTo("0 PASS:v11.0.0");
        assertThat(version(tools, harness, tmp, files.get("other"), "latest")).isEqualTo("0 PASS:v11.0.1");
        assertThat(version(tools, harness, tmp, files.get("other"), "v11.0.0"))
                .startsWith("1 FAIL:the signed SHA256SUMS belongs to release v11.0.1, not to v11.0.0");
        for (String bad : List.of("none", "second", "nov", "extra", "space", "empty")) {
            for (String expected : List.of("v11.0.0", "latest")) {
                assertThat(version(tools, harness, tmp, files.get(bad), expected)).as(bad + " " + expected)
                        .startsWith("1 FAIL:the signed SHA256SUMS does not name its release");
            }
        }
        assertThat(version(tools, harness, tmp, tmp.resolve("missing"), "latest")).startsWith("1 ")
                .contains("FAIL:the signed SHA256SUMS does not name its release");
    }

    private static String shell(Tools tools, Path harness, Path tmp, Map<String, String> env, String mode, Path sums, Path sig)
            throws Exception {
        return tools.runShell(tmp, env, harness.toString(), mode, sums.toString(), sig.toString());
    }

    private static String version(Tools tools, Path harness, Path tmp, Path sums, String expected) throws Exception {
        return tools.runShell(tmp, Map.of(), harness.toString(), "version", sums.toString(), expected);
    }

    // ---- install.sh and install-hook.sh, whole, against a fake release ----------------------------------------------

    private enum Sig { GOOD, MISSING, FORGED, OTHER_KEY, OTHER_NAMESPACE, CHANGED_SUMS, GOOD_BUT_CHANGED_JAR, OTHER_RELEASE,
        NO_RELEASE_LINE }

    /** What a release has of the host updater: it is listed in SHA256SUMS and there, listed and not there, there and not listed. */
    private enum Updater { NONE, LISTED, LISTED_MISSING, NOT_LISTED }

    /** The tag that a release of a case names when it is not the one of the script (a signed release of another version). */
    private static final String OTHER_TAG = "v0.0.1";

    /** A release in a directory: three server jars and two hook jars, SHA256SUMS of them, and the updater as the case says. */
    private record Release(Path dir, Path sums) {

        static Release make(Path dir, String tag, boolean releaseLine, Updater updater, String updaterName) throws IOException {
            Files.createDirectories(dir);
            StringBuilder lines = new StringBuilder();
            if (releaseLine) {
                lines.append("# veridger-release ").append(tag).append('\n');
            }
            List<String> names = new ArrayList<>(List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar",
                    "ledger-client-hook.jar", "ledger-hook-resident.jar"));
            if (updater != Updater.NONE) {
                names.add(updaterName);
            }
            for (String name : names) {
                byte[] content = ("content of " + name).getBytes(StandardCharsets.US_ASCII);
                if (updater != Updater.LISTED_MISSING || !name.equals(updaterName)) {
                    Files.write(dir.resolve(name), content);
                }
                if (updater != Updater.NOT_LISTED || !name.equals(updaterName)) {
                    lines.append(digest(content)).append("  ").append(name).append('\n');
                }
            }
            return new Release(dir, Files.writeString(dir.resolve("SHA256SUMS"), lines.toString()));
        }
    }

    private static String digest(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The copy of a script that a test runs: its pinned key is the key of the test, and a curl that serves the directory of the
     * environment variable FAKE_RELEASE and records every URL (and, for the hook installer, a python3 that does nothing) come as
     * shell functions, which go before every program of the PATH. The scripts themselves have no such seam: only this copy has it.
     */
    private static Path copyWithKey(String script, Path to, String key) throws IOException {
        return Files.writeString(to, withSeam(Repository.read(script), key, true));
    }

    /**
     * The text of a script with the key of the test and the seam. {@code fakePython} makes python3 a function that does nothing:
     * the hook installer would merge the settings of the user with it; the host updater needs the real one for its file operations.
     */
    private static String withSeam(String text, String key, boolean fakePython) {
        String replaced = text.replaceFirst("(?m)^RELEASE_SIGNING_KEY='[^']*'$", Matcher.quoteReplacement("RELEASE_SIGNING_KEY='" + key + "'"));
        assertThat(replaced).isNotEqualTo(text);
        String seam = String.join("\n", "set -eu",
                "curl() {",
                "  out=; url=",
                "  while [ $# -gt 0 ]; do",
                "    case $1 in",
                "      -o) out=$2; shift 2 ;;",
                "      --proto|--proto-redir|--max-time) shift 2 ;;",
                "      -*) shift ;;",
                "      *) url=$1; shift ;;",
                "    esac",
                "  done",
                "  name=${url##*/}",
                "  echo \"$url\" >> \"$FAKE_RELEASE/.requests\"",
                "  [ -f \"$FAKE_RELEASE/$name\" ] || return 22",
                "  cp \"$FAKE_RELEASE/$name\" \"$out\"",
                "}",
                fakePython
                        ? """
                                python3() {
                                  if [ $# -eq 4 ]; then FAKE_HOOK_JAVA=$2; FAKE_HOOK_JAR=$3;
                                  elif [ $# -eq 3 ] && [ -n "${FAKE_HOOK_JAVA:-}" ]; then printf "'%s' -jar '%s' %s" "$FAKE_HOOK_JAVA" "$FAKE_HOOK_JAR" "$3"; fi
                                  return 0
                                }\
                                """
                        : ":",
                "systemctl() { return 0; }",
                "launchctl() { return 0; }",
                "flock() { return 0; }", "");
        assertThat(replaced).contains("\nset -eu\n");
        return replaced.replaceFirst("\nset -eu\n", Matcher.quoteReplacement("\n" + seam));
    }

    /** A java that prints the answer of the resident hook; the scripts run it by the path they are given with --java. */
    private static Path fakeJava(Path dir) throws IOException {
        // the hook signs for the client that is its last argument: the author of the smoke test is <vendor>:install-smoke
        Path java = Files.writeString(Files.createDirectories(dir).resolve("fake-java"), "#!/bin/sh\nfor last in \"$@\"; do :; done\n"
                + "if [ \"$last\" = codex ]; then echo '" + ATTESTATION.replace("Y2xhdWRlOmluc3RhbGwtc21va2U", "Y29kZXg6aW5zdGFsbC1zbW9rZQ")
                + "'; else echo '" + ATTESTATION + "'; fi\n");
        assertThat(java.toFile().setExecutable(true)).isTrue();
        return java;
    }

    /** A copy of a signature file with one character of its body changed (the signature of the file, not an armor line). */
    private static Path forge(Path signature, Path to) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(signature));
        String body = lines.get(1);
        lines.set(1, body.substring(0, 20) + (body.charAt(20) == 'A' ? 'B' : 'A') + body.substring(21));
        return Files.write(to, lines);
    }

    private static String posix(Path path) {
        String text = path.toAbsolutePath().toString().replace('\\', '/');
        return text.matches("^[A-Za-z]:/.*") ? "/" + Character.toLowerCase(text.charAt(0)) + text.substring(2) : text;
    }

    /** The URLs that the script asked for, in order. */
    private static List<String> urls(Path release) throws IOException {
        Path file = release.resolve(".requests");
        return Files.exists(file) ? Files.readAllLines(file).stream().map(String::strip).filter(line -> !line.isEmpty()).toList()
                : List.of();
    }

    /** The names of the files that the script asked for, in order. */
    private static List<String> requests(Path release) throws IOException {
        return urls(release).stream().map(url -> url.substring(url.lastIndexOf('/') + 1)).toList();
    }

    private static void prepare(Tools tools, Keys keys, Path release, Sig sig) throws Exception {
        prepare(tools, keys, release, sig, tag(), Updater.NONE, "veridger-updater.sh");
    }

    /** Makes the release of a case: the files, SHA256SUMS naming {@code tag} (or another, or none) and the signature of the case. */
    private static void prepare(Tools tools, Keys keys, Path release, Sig sig, String tag, Updater updater, String updaterName)
            throws Exception {
        Release made = Release.make(release, sig == Sig.OTHER_RELEASE ? OTHER_TAG : tag, sig != Sig.NO_RELEASE_LINE, updater,
                updaterName);
        Path out = release.resolve("SHA256SUMS.sig");
        switch (sig) {
            case GOOD, GOOD_BUT_CHANGED_JAR, OTHER_RELEASE, NO_RELEASE_LINE -> tools.sign(keys.a, NAMESPACE, made.sums, out);
            case MISSING -> { }
            case FORGED -> {
                tools.sign(keys.a, NAMESPACE, made.sums, out);
                forge(out, out);
            }
            case OTHER_KEY -> tools.sign(keys.b, NAMESPACE, made.sums, out);
            case OTHER_NAMESPACE -> tools.sign(keys.a, "other-namespace", made.sums, out);
            case CHANGED_SUMS -> {
                tools.sign(keys.a, NAMESPACE, made.sums, out);
                Files.writeString(made.sums, Files.readString(made.sums).replace("  ledger-cli.jar", "  ledger-cli.jax"));
            }
            default -> throw new IllegalStateException();
        }
        if (sig == Sig.GOOD_BUT_CHANGED_JAR) {
            Files.writeString(release.resolve("ledger-cli.jar"), "a jar that is not the one of SHA256SUMS");
            Files.writeString(release.resolve("ledger-client-hook.jar"), "a jar that is not the one of SHA256SUMS");
        }
    }

    /** What a script says when it refuses the release of a case that it downloaded. */
    private static String downloadRefusal(Sig sig, String expectedTag) {
        return switch (sig) {
            case MISSING -> "failed to download SHA256SUMS.sig";
            case OTHER_RELEASE -> "belongs to release " + OTHER_TAG + ", not to " + expectedTag;
            case NO_RELEASE_LINE -> "does not name its release";
            default -> "the signature of SHA256SUMS is not valid for the Veridger release key";
        };
    }

    private static String installShRun(Tools tools, Path script, Path release, Path tmp, String... options) throws Exception {
        Path java = fakeJava(tmp.resolve("java-" + release.getFileName()));
        List<String> args = new ArrayList<>();
        args.add(script.toString());
        args.add("--java=" + posix(java));
        args.addAll(List.of(options));
        return tools.runShell(tmp, Map.of("FAKE_RELEASE", posix(release)), args.toArray(String[]::new));
    }

    @Test
    @DisplayName("REL-05 install.sh downloads the signature first and installs nothing when it is missing, forged, of another key or namespace, of another release, names none, or when SHA256SUMS changed; a signed release goes on to the hash check, which refuses a changed jar")
    void rel05_installShAgainstAFakeRelease(@TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.ofClass(tools);
        Path script = copyWithKey("deploy/install.sh", tmp.resolve("install.sh"), keys.aPublic);
        Path release = tmp.resolve("release");
        prepare(tools, keys, release, Sig.GOOD);
        String signed = installShRun(tools, script, release, tmp);
        assertThat(signed).startsWith("1 ").contains("downloading Veridger release artifacts", "an option is missing",
                "the signature is valid for release " + tag());
        assertThat(requests(release)).startsWith("SHA256SUMS", "SHA256SUMS.sig", "ledger-cli.jar");

        for (Sig bad : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.CHANGED_SUMS, Sig.OTHER_RELEASE,
                Sig.NO_RELEASE_LINE)) {
            Path fresh = tmp.resolve("release-" + bad);
            prepare(tools, keys, fresh, bad);
            String out = installShRun(tools, script, fresh, tmp);
            assertThat(out).as(bad.toString()).startsWith("1 ");
            assertThat(out).as(bad.toString()).contains(downloadRefusal(bad, tag()));
            assertThat(requests(fresh)).as(bad.toString()).doesNotContain("ledger-cli.jar");
        }
        Path tampered = tmp.resolve("release-jar");
        prepare(tools, keys, tampered, Sig.GOOD_BUT_CHANGED_JAR);
        assertThat(installShRun(tools, script, tampered, tmp)).startsWith("1 ")
                .contains("SHA-256 verification failed for ledger-cli.jar");

        // the host updater: listed in the signed SHA256SUMS, it has to be downloaded and to match; not listed, it is not asked for
        for (Updater updater : List.of(Updater.LISTED, Updater.LISTED_MISSING, Updater.NOT_LISTED)) {
            Path withUpdater = tmp.resolve("release-" + updater);
            prepare(tools, keys, withUpdater, Sig.GOOD, tag(), updater, "veridger-updater.sh");
            String out = installShRun(tools, script, withUpdater, tmp);
            assertThat(out).as(updater.toString()).startsWith("1 ");
            if (updater == Updater.LISTED_MISSING) {
                assertThat(out).contains("failed to download veridger-updater.sh");
                assertThat(out).doesNotContain("an option is missing");
            } else {
                assertThat(out).contains("an option is missing");
                assertThat(requests(withUpdater).contains("veridger-updater.sh")).as(updater.toString()).isEqualTo(updater == Updater.LISTED);
            }
        }
        Path changedUpdater = tmp.resolve("release-updater-changed");
        prepare(tools, keys, changedUpdater, Sig.GOOD, tag(), Updater.LISTED, "veridger-updater.sh");
        Files.writeString(changedUpdater.resolve("veridger-updater.sh"), "#!/bin/sh\necho an updater that is not the signed one\n");
        assertThat(installShRun(tools, script, changedUpdater, tmp)).startsWith("1 ")
                .contains("SHA-256 verification failed for veridger-updater.sh");
    }

    @Test
    @DisplayName("REL-13 the version that install.sh asks for is on the URL, and the signed SHA256SUMS has to name it: the default is the release of the script, --version=vX asks for vX, --version=latest takes the latest download URL and any named release; a release that names another version or none is refused")
    void rel13_requestedVersionAndTheNamedRelease(@TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.ofClass(tools);
        Path script = copyWithKey("deploy/install.sh", tmp.resolve("install.sh"), keys.aPublic);

        Path byDefault = tmp.resolve("default");
        prepare(tools, keys, byDefault, Sig.GOOD);
        assertThat(installShRun(tools, script, byDefault, tmp)).contains("an option is missing");
        assertThat(urls(byDefault)).first().isEqualTo(GITHUB + "download/" + tag() + "/SHA256SUMS");
        assertThat(urls(byDefault)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "download/" + tag() + "/"));

        Path older = tmp.resolve("older");
        prepare(tools, keys, older, Sig.GOOD, "v10.0.2", Updater.NONE, "veridger-updater.sh");
        assertThat(installShRun(tools, script, older, tmp, "--version=v10.0.2")).contains("an option is missing");
        assertThat(urls(older)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "download/v10.0.2/"));

        Path wrongRelease = tmp.resolve("wrong-release");
        prepare(tools, keys, wrongRelease, Sig.GOOD);
        assertThat(installShRun(tools, script, wrongRelease, tmp, "--version=v10.0.2")).startsWith("1 ")
                .contains("belongs to release " + tag() + ", not to v10.0.2");
        assertThat(requests(wrongRelease)).doesNotContain("ledger-cli.jar");

        Path latest = tmp.resolve("latest");
        prepare(tools, keys, latest, Sig.GOOD, "v10.0.9", Updater.NONE, "veridger-updater.sh");
        String out = installShRun(tools, script, latest, tmp, "--version=latest");
        assertThat(out).contains("an option is missing", "the signature is valid for release v10.0.9");
        assertThat(urls(latest)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "latest/download/"));

        Path latestWithoutLine = tmp.resolve("latest-no-line");
        prepare(tools, keys, latestWithoutLine, Sig.NO_RELEASE_LINE);
        assertThat(installShRun(tools, script, latestWithoutLine, tmp, "--version=latest")).startsWith("1 ")
                .contains("does not name its release");
        assertThat(requests(latestWithoutLine)).doesNotContain("ledger-cli.jar");

        // a local directory: any release when no version is given, the release that was asked for when one is
        Path localOther = tmp.resolve("local-other");
        prepare(tools, keys, localOther, Sig.OTHER_RELEASE);
        assertThat(installShRun(tools, script, localOther, tmp, "--jars=" + localOther)).contains("an option is missing");
        assertThat(installShRun(tools, script, localOther, tmp, "--jars=" + localOther, "--version=" + tag())).startsWith("1 ")
                .contains("belongs to release " + OTHER_TAG + ", not to " + tag());
        Path localNoLine = tmp.resolve("local-no-line");
        prepare(tools, keys, localNoLine, Sig.NO_RELEASE_LINE);
        assertThat(installShRun(tools, script, localNoLine, tmp, "--jars=" + localNoLine)).startsWith("1 ")
                .contains("does not name its release");
    }

    @Test
    @DisplayName("REL-06 install-hook.sh from a release installs only a signed release of the version it asked for, and from --jars verifies SHA256SUMS, its signature and its release when they are there, and takes jars of your own as before")
    void rel06_installHookShDownloadAndLocalJars(@TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.ofClass(tools);
        Path script = copyWithKey("deploy/install-hook.sh", tmp.resolve("install-hook.sh"), keys.aPublic);

        // a signed release is installed under the version of the script
        Path release = tmp.resolve("release");
        prepare(tools, keys, release, Sig.GOOD);
        Path home = Files.createDirectories(tmp.resolve("home"));
        String ok = hookOutcome(tools, script, release, tmp, home, "--hosts=claude");
        assertThat(ok).startsWith("0 ").contains("verified", "the signature is valid for release " + tag());
        assertThat(requests(release)).startsWith("SHA256SUMS", "SHA256SUMS.sig", "ledger-client-hook.jar");
        assertThat(urls(release)).first().isEqualTo(GITHUB + "download/" + tag() + "/SHA256SUMS");
        assertThat(home.resolve("data/veridger-hook/" + rootVersion() + "/ledger-client-hook.jar")).isRegularFile();

        for (Sig bad : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.CHANGED_SUMS, Sig.OTHER_RELEASE,
                Sig.NO_RELEASE_LINE)) {
            Path fresh = tmp.resolve("release-" + bad);
            prepare(tools, keys, fresh, bad);
            Path freshHome = Files.createDirectories(tmp.resolve("home-" + bad));
            String out = hookOutcome(tools, script, fresh, tmp, freshHome, "--hosts=claude");
            assertThat(out).as(bad.toString()).startsWith("1 ");
            assertThat(out).as(bad.toString()).contains(downloadRefusal(bad, tag()));
            assertThat(requests(fresh)).as(bad.toString()).doesNotContain("ledger-client-hook.jar");
            assertThat(freshHome.resolve("data")).as("nothing is installed: " + bad).doesNotExist();
        }
        // another version asked for: its URL, and the release that the signed file names has to be that one
        Path older = tmp.resolve("older");
        prepare(tools, keys, older, Sig.GOOD, "v10.0.2", Updater.NONE, "veridger-updater.sh");
        assertThat(hookOutcome(tools, script, older, tmp, Files.createDirectories(tmp.resolve("home-older")), "--hosts=claude",
                "--version=v10.0.2")).startsWith("0 ");
        assertThat(urls(older)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "download/v10.0.2/"));
        Path wrong = tmp.resolve("wrong");
        prepare(tools, keys, wrong, Sig.GOOD);
        Path wrongHome = Files.createDirectories(tmp.resolve("home-wrong"));
        assertThat(hookOutcome(tools, script, wrong, tmp, wrongHome, "--hosts=claude", "--version=v10.0.2")).startsWith("1 ")
                .contains("belongs to release " + tag() + ", not to v10.0.2");
        assertThat(wrongHome.resolve("data")).doesNotExist();
        Path latest = tmp.resolve("latest");
        prepare(tools, keys, latest, Sig.GOOD, "v10.0.9", Updater.NONE, "veridger-updater.sh");
        assertThat(hookOutcome(tools, script, latest, tmp, Files.createDirectories(tmp.resolve("home-latest")), "--hosts=claude",
                "--version=latest")).startsWith("0 ").contains("the signature is valid for release v10.0.9");
        assertThat(urls(latest)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "latest/download/"));

        // --jars: a directory of your own jars (no SHA256SUMS, no signature) is installed as "local"
        Path own = Files.createDirectories(tmp.resolve("own"));
        Files.writeString(own.resolve("ledger-client-hook.jar"), "mine");
        Files.writeString(own.resolve("ledger-hook-resident.jar"), "mine");
        Path ownHome = Files.createDirectories(tmp.resolve("own-home"));
        String local = hookOutcome(tools, script, own, tmp, ownHome, "--hosts=claude", "--jars=" + own);
        assertThat(local).startsWith("0 ");
        assertThat(ownHome.resolve("data/veridger-hook/local/ledger-client-hook.jar")).isRegularFile();

        // --jars: a signed release directory is verified, and every other state of it is refused
        for (Sig state : List.of(Sig.GOOD, Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.CHANGED_SUMS,
                Sig.GOOD_BUT_CHANGED_JAR, Sig.NO_RELEASE_LINE)) {
            Path dir = tmp.resolve("local-" + state);
            prepare(tools, keys, dir, state);
            Path h = Files.createDirectories(tmp.resolve("local-home-" + state));
            String out = hookOutcome(tools, script, dir, tmp, h, "--hosts=claude", "--jars=" + dir);
            if (state == Sig.GOOD) {
                assertThat(out).startsWith("0 ");
                assertThat(h.resolve("data/veridger-hook/local/ledger-client-hook.jar")).isRegularFile();
                continue;
            }
            assertThat(out).as(state.toString()).startsWith("1 ");
            assertThat(h.resolve("data")).as("nothing is installed: " + state).doesNotExist();
            switch (state) {
                case MISSING -> assertThat(out).contains("the release is not signed");
                case GOOD_BUT_CHANGED_JAR -> assertThat(out).contains("SHA-256 verification failed for ledger-client-hook.jar");
                case CHANGED_SUMS -> assertThat(out).contains("the signature of SHA256SUMS is not valid");
                case NO_RELEASE_LINE -> assertThat(out).contains("does not name its release");
                default -> assertThat(out).contains("the signature of SHA256SUMS is not valid for the Veridger release key");
            }
        }
        // a directory of another release: taken without --version, refused when the version is asked for
        Path other = tmp.resolve("local-other-release");
        prepare(tools, keys, other, Sig.OTHER_RELEASE);
        assertThat(hookOutcome(tools, script, other, tmp, Files.createDirectories(tmp.resolve("home-other-ok")), "--hosts=claude",
                "--jars=" + other)).startsWith("0 ");
        assertThat(hookOutcome(tools, script, other, tmp, Files.createDirectories(tmp.resolve("home-other-no")), "--hosts=claude",
                "--jars=" + other, "--version=" + tag())).startsWith("1 ").contains("belongs to release " + OTHER_TAG);
        // a signature without SHA256SUMS
        Path lone = Files.createDirectories(tmp.resolve("lone"));
        Files.writeString(lone.resolve("ledger-client-hook.jar"), "mine");
        Files.writeString(lone.resolve("ledger-hook-resident.jar"), "mine");
        Files.writeString(lone.resolve("SHA256SUMS.sig"), "-----BEGIN SSH SIGNATURE-----\n-----END SSH SIGNATURE-----\n");
        assertThat(hookOutcome(tools, script, lone, tmp, Files.createDirectories(tmp.resolve("lone-home")), "--hosts=claude",
                "--jars=" + lone)).startsWith("1 ").contains("holds SHA256SUMS.sig but no SHA256SUMS");

        // the Codex host takes the same path: nothing of it is written for a release that is not verified, and a verified
        // release is installed and passes the smoke test of Codex (the signed attestation of codex:install-smoke)
        Path codexBad = tmp.resolve("codex-forged");
        prepare(tools, keys, codexBad, Sig.FORGED);
        Path codexBadHome = Files.createDirectories(tmp.resolve("codex-forged-home"));
        assertThat(hookOutcome(tools, script, codexBad, tmp, codexBadHome, "--hosts=codex")).startsWith("1 ");
        assertThat(requests(codexBad)).doesNotContain("ledger-client-hook.jar");
        assertThat(codexBadHome.resolve(".codex")).doesNotExist();
        assertThat(codexBadHome.resolve("data")).doesNotExist();
        Path codexOk = tmp.resolve("codex-good");
        prepare(tools, keys, codexOk, Sig.GOOD);
        Path codexOkHome = Files.createDirectories(tmp.resolve("codex-good-home"));
        assertThat(hookOutcome(tools, script, codexOk, tmp, codexOkHome, "--hosts=codex")).startsWith("0 ")
                .contains("verified");
        assertThat(codexOkHome.resolve("data/veridger-hook/" + rootVersion() + "/ledger-client-hook.jar")).isRegularFile();
    }

    private static String hookOutcome(Tools tools, Path script, Path release, Path tmp, Path home, String... options) throws Exception {
        Path java = fakeJava(tmp.resolve("java-" + release.getFileName() + "-" + home.getFileName()));
        List<String> args = new ArrayList<>();
        args.add(script.toString());
        args.add("--java=" + posix(java));
        args.addAll(List.of(options));
        // a HOME of its own: nothing of the profile of the user is read or written (python3 is a function of the copy)
        return tools.runShell(tmp, Map.of("FAKE_RELEASE", posix(release), "HOME", home.toString(), "USERPROFILE", home.toString(),
                "XDG_DATA_HOME", home.resolve("data").toString(), "XDG_CONFIG_HOME", home.resolve("config").toString()),
                args.toArray(String[]::new));
    }

    @Test
    @DisplayName("REL-14 veridger-updater.sh, run on a root of its own with a fake release, copies and installs nothing and reports FAILED when SHA256SUMS.sig is missing, forged, of another key or namespace, of another release than the requested one, or names none; a good signature goes on to the schema plan")
    void rel14_updaterAgainstAFakeRelease(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasPosixShell(), "the updater uses O_NOFOLLOW directory operations of a POSIX host");
        Assumptions.assumeTrue(onPath("python3") != null, "the updater needs python3 for those operations");
        Tools tools = Tools.require();
        Keys keys = Keys.ofClass(tools);
        // the copy: a root of its own instead of /opt, /etc and /var/tmp, no flock, a curl that serves the fake release
        String copy = withSeam(Repository.read("deploy/veridger-updater.sh"), keys.aPublic, false)
                .replace("\nLIB=/opt/$NAME\n", "\nLIB=$TESTROOT/opt/$NAME\n").replace("\nETC=/etc/$NAME\n", "\nETC=$TESTROOT/etc/$NAME\n")
                .replace("mktemp -d /var/tmp/veridger-update.XXXXXXXX", "mktemp -d \"$TESTROOT/tmp/veridger-update.XXXXXXXX\"");
        assertThat(copy).contains("$TESTROOT/opt/$NAME", "$TESTROOT/etc/$NAME", "$TESTROOT/tmp/veridger-update");
        Path script = Files.writeString(tmp.resolve("updater.sh"), copy);

        for (Sig sig : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.OTHER_RELEASE, Sig.NO_RELEASE_LINE,
                Sig.GOOD)) {
            Path root = Files.createDirectories(tmp.resolve("root-" + sig));
            Path release = tmp.resolve("release-" + sig);
            prepare(tools, keys, release, sig, "v11.0.1", Updater.NONE, "veridger-updater.sh");
            Path lib = Files.createDirectories(root.resolve("opt/veridger"));
            Path update = Files.createDirectories(root.resolve("etc/veridger/update/staged"));
            Files.createDirectories(root.resolve("tmp"));
            StringBuilder request = new StringBuilder("targetVersion=11.0.1\n");
            for (String jar : List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar")) {
                byte[] content = ("content of " + jar).getBytes(StandardCharsets.US_ASCII);
                Files.write(update.resolve(jar), content);
                request.append("sha256.").append(jar).append('=').append(digest(content)).append('\n');
            }
            Path requestFile = Files.writeString(update.getParent().resolve("request.properties"), request.toString());
            Path java = Files.writeString(root.resolve("fake-java"), "#!/bin/sh\necho \"$*\" >> \"$TESTROOT/java.log\"\nexit 1\n");
            assertThat(java.toFile().setExecutable(true)).isTrue();

            String out = tools.runShell(tmp, Map.of("FAKE_RELEASE", posix(release), "TESTROOT", posix(root), "HOME", root.toString()),
                    script.toString(), "--java=" + posix(java));
            Path statusFile = update.getParent().resolve("status.properties");
            // what the updater printed is part of the message, so that a failure on another host can be read from the log
            assertThat(statusFile).as("the updater answers with a status (%s): %s", sig, out).isRegularFile();
            String status = Files.readString(statusFile);
            assertThat(status).as(sig + ": " + out).contains("state=FAILED");
            assertThat(requestFile).as("the request is answered: " + sig).doesNotExist();
            assertThat(lib.resolve("ledger-cli.jar")).as("no jar is installed: " + sig).doesNotExist();
            assertThat(urls(release)).as(sig.toString()).first().isEqualTo(GITHUB + "download/v11.0.1/SHA256SUMS");
            if (sig == Sig.GOOD) {
                assertThat(status).contains("Schema preflight failed");
                assertThat(Files.readString(root.resolve("java.log"))).contains("host-update plan");
                continue;
            }
            assertThat(root.resolve("java.log")).as("nothing is run: " + sig).doesNotExist();
            assertThat(status).as(sig.toString()).contains(switch (sig) {
                case MISSING -> "the release is not signed";
                case OTHER_RELEASE -> "belongs to release " + OTHER_TAG + ", not to v11.0.1";
                case NO_RELEASE_LINE -> "does not name its release";
                default -> "is not valid for the Veridger release key";
            });
        }
    }

    // ---- the functions of the Windows scripts ------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd" })
    @DisplayName("REL-07 Test-ReleaseSignature and Test-ReleaseVersion of each Windows script (Windows PowerShell with the OpenSSH client) accept the signature of the pinned key and the expected release and refuse no signature, a forged one, the key or namespace of another, a changed manifest, another release, none, and a host without ssh-keygen.exe in System32\\OpenSSH, whatever the PATH has; SystemRoot of the caller does not choose the ssh-keygen")
    void rel07_powerShellFunctionMatrix(String script, @TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path sums = tmp.resolve("SHA256SUMS");
        Files.writeString(sums, "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\n");
        Path good = tools.sign(keys.a, NAMESPACE, sums, tmp.resolve("good.sig"));
        Path otherKey = tools.sign(keys.b, NAMESPACE, sums, tmp.resolve("other-key.sig"));
        Path otherNamespace = tools.sign(keys.a, "other-namespace", sums, tmp.resolve("other-ns.sig"));
        Path forged = forge(good, tmp.resolve("forged.sig"));
        Path changed = Files.writeString(tmp.resolve("changed"), Files.readString(sums).replace('1', '2'));

        String text = Repository.read(script);
        Matcher sig = Pattern.compile("(?ms)^function Test-ReleaseSignature.*?^}").matcher(text);
        Matcher release = Pattern.compile("(?ms)^function Test-ReleaseVersion.*?^}").matcher(text);
        assertThat(sig.find()).as(script).isTrue();
        assertThat(release.find()).as(script).isTrue();
        // the updater (SYSTEM) keeps the files of the signature check in its closed work folder, which is $work; the installers
        // take a temporary file of the folder of the user that runs them and do not read it
        Path harness = Files.writeString(tmp.resolve("harness.ps1"), "$releaseSigningKey = '" + keys.aPublic + "'\r\n"
                + "$work = '" + tmp.toString().replace("'", "''") + "'\r\n"
                + WindowsChildBlock.of(script).replace("\n", "\r\n") + "\r\n" + sig.group()
                + "\r\n" + release.group() + "\r\n"
                + "$mode = $args[0]\r\n"
                + "try {\r\n"
                + "  if ($mode -eq 'version') { $tag = Test-ReleaseVersion $args[1] $args[2]; Write-Output ('PASS:' + $tag); exit 0 }\r\n"
                // SystemRoot of the caller names a folder without the OpenSSH client: the function takes the system folder of Windows
                + "  if ($mode -eq 'rootdecoy') { $env:SystemRoot = $args[3] }\r\n"
                + "  Test-ReleaseSignature $args[1] $args[2]; Write-Output 'PASS'; exit 0\r\n"
                + "} catch { Write-Output ('FAIL:' + $_.Exception.Message); exit 1 }\r\n");

        assertThat(powershell(harness, "sig", sums, good)).isEqualTo("0 PASS");
        assertThat(powershell(harness, "sig", sums, tmp.resolve("missing.sig"))).startsWith("1 FAIL:The release is not signed");
        for (Path bad : List.of(forged, otherKey, otherNamespace)) {
            String out = powershell(harness, "sig", sums, bad);
            assertThat(out).as(bad.getFileName().toString())
                    .startsWith("1 FAIL:The signature of SHA256SUMS is not valid for the Veridger release key");
            assertThat(out).contains("(ssh-keygen said: ").contains("OpenSSH 8.0 or newer is required)");
        }
        assertThat(powershell(harness, "sig", changed, good)).startsWith("1 FAIL:The signature of SHA256SUMS is not valid");
        Path emptyRoot = Files.createDirectories(tmp.resolve("empty-root"));
        assertThat(powershell(harness, "rootdecoy", sums, good, emptyRoot)).as("SystemRoot chooses no ssh-keygen").isEqualTo("0 PASS");
        // a Windows without the OpenSSH client: the copy of the function looks in a folder that has none (the PATH of this
        // machine may have one)
        String system = "Join-Path ([Environment]::SystemDirectory) 'OpenSSH\\ssh-keygen.exe'";
        assertThat(sig.group()).contains(system);
        Path noKeygen = Files.writeString(tmp.resolve("harness-nokeygen.ps1"), "$noKeygenFolder = $args[3]\r\n"
                + Files.readString(harness).replace(system, "Join-Path $noKeygenFolder 'OpenSSH\\ssh-keygen.exe'"));
        assertThat(powershell(noKeygen, "nokeygen", sums, good, emptyRoot))
                .startsWith("1 FAIL:ssh-keygen.exe was not found in the System32\\OpenSSH folder of Windows")
                .contains("OpenSSH Client").contains("The PATH is not searched");

        Map<String, String> manifests = powerShellVersionManifests();
        Map<String, Path> files = manifestFiles(tmp, manifests);
        assertThat(powershell(harness, "version", files.get("good"), "v11.0.0")).isEqualTo("0 PASS:v11.0.0");
        assertThat(powershell(harness, "version", files.get("lf"), "v11.0.0")).isEqualTo("0 PASS:v11.0.0");
        assertThat(powershell(harness, "version", files.get("other"), "latest")).isEqualTo("0 PASS:v11.0.1");
        assertThat(powershell(harness, "version", files.get("other"), "v11.0.0"))
                .startsWith("1 FAIL:The signed SHA256SUMS belongs to release v11.0.1, not to v11.0.0");
        for (String bad : List.of("none", "second", "nov", "extra")) {
            for (String expected : List.of("v11.0.0", "latest")) {
                assertThat(powershell(harness, "version", files.get(bad), expected)).as(bad + " " + expected)
                        .startsWith("1 FAIL:The signed SHA256SUMS does not name its release");
            }
        }
    }

    /** The manifests of the version check of the shell scripts (LF lines), by name. */
    private static Map<String, String> shellVersionManifests() {
        String body = "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\n";
        Map<String, String> manifests = new java.util.LinkedHashMap<>();
        manifests.put("good", "# veridger-release v11.0.0\n" + body);
        manifests.put("crlf", "# veridger-release v11.0.0\r\n" + body.replace("\n", "\r\n"));
        manifests.put("other", "# veridger-release v11.0.1\n" + body);
        manifests.put("none", body);
        manifests.put("second", body + "# veridger-release v11.0.0\n");
        manifests.put("nov", "# veridger-release 11.0.0\n" + body);
        manifests.put("extra", "# veridger-release v11.0.0 x\n" + body);
        manifests.put("space", " # veridger-release v11.0.0\n" + body);
        manifests.put("empty", "");
        return manifests;
    }

    /** The manifests of the version check of the PowerShell scripts (CR LF lines), by name. */
    private static Map<String, String> powerShellVersionManifests() {
        String body = "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\r\n";
        Map<String, String> manifests = new java.util.LinkedHashMap<>();
        manifests.put("good", "# veridger-release v11.0.0\r\n" + body);
        manifests.put("lf", "# veridger-release v11.0.0\n" + body.replace("\r\n", "\n"));
        manifests.put("other", "# veridger-release v11.0.1\r\n" + body);
        manifests.put("none", body);
        manifests.put("second", body + "# veridger-release v11.0.0\r\n");
        manifests.put("nov", "# veridger-release 11.0.0\r\n" + body);
        manifests.put("extra", "# veridger-release v11.0.0 x\r\n" + body);
        return manifests;
    }

    /** Each manifest in a file of its own in {@code tmp}, by its name. */
    private static Map<String, Path> manifestFiles(Path tmp, Map<String, String> manifests) throws IOException {
        Map<String, Path> files = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : manifests.entrySet()) {
            files.put(entry.getKey(), Files.writeString(tmp.resolve("sums-" + entry.getKey()), entry.getValue()));
        }
        return files;
    }

    /** The copy of a Windows script whose pinned key is the key of the test. */
    private static Path cmdCopyWithKey(String script, Path to, String key, String extraPowerShell) throws IOException {
        String text = Repository.read(script);
        String replaced = text.replaceFirst("(?m)^\\$releaseSigningKey = '[^']*'",
                Matcher.quoteReplacement("$releaseSigningKey = '" + key + "'"));
        assertThat(replaced).isNotEqualTo(text);
        if (!extraPowerShell.isEmpty()) {
            assertThat(replaced).contains("$serverJars = @(");
            replaced = replaced.replace("$serverJars = @(", extraPowerShell + "$serverJars = @(");
        }
        return Files.writeString(to, replaced);
    }

    @Test
    @DisplayName("REL-08 install-hook.cmd from --jars verifies SHA256SUMS, its signature and its release when they are there (run by cmd.exe), refuses a changed jar, a forged signature and a SHA256SUMS that names no release, and installs jars of your own as before")
    void rel08_installHookCmdLocalJars(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = cmdCopyWithKey("deploy/install-hook.cmd", tmp.resolve("install-hook.cmd"), keys.aPublic, "");
        Path fakeJava = Files.writeString(tmp.resolve("fake-java.cmd"), "@echo off\r\necho " + ATTESTATION + "\r\n",
                StandardCharsets.US_ASCII);

        // the one run through cmd.exe: the options of the command line, the hand-over to PowerShell and the installation
        Path goodDir = tmp.resolve("jars-" + Sig.GOOD);
        prepare(tools, keys, goodDir, Sig.GOOD);
        Path goodHome = Files.createDirectories(tmp.resolve("home-" + Sig.GOOD));
        Path goodLocal = Files.createDirectories(tmp.resolve("local-" + Sig.GOOD));
        InstallerSandbox goodSandbox = InstallerSandbox.in(tmp.resolve("sandbox-" + Sig.GOOD));
        Path runner = Files.writeString(tmp.resolve("run-" + Sig.GOOD + ".cmd"), "@echo off\r\nchcp 65001>nul\r\ncall \""
                + goodSandbox.hookInstaller(script)
                + "\" --hosts=claude --jars=\"" + goodDir + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "USERPROFILE", goodHome.toString());
        ChildEnvironment.put(builder.environment(), "HOME", goodHome.toString());
        ChildEnvironment.put(builder.environment(), "LOCALAPPDATA", goodLocal.toString());
        // Windows PowerShell started from PowerShell 7 would take its module path
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        goodSandbox.apply(builder);
        Process process = builder.start();
        String goodOut;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            goodOut = processReader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(goodOut).isTrue();
        assertThat(process.exitValue()).as(goodOut).isZero();
        assertThat(goodLocal.resolve("Programs/veridger-hook/local/ledger-client-hook.jar")).isRegularFile();
        assertThat(goodSandbox.calls()).as("the task was registered with the schtasks of the test, not with the real one")
                .hasSize(1).first().asString().startsWith("/Create /TN \"Veridger Hook Resident\" /XML ");

        // the refusals are decided by the PowerShell part, which gets what the batch part gives it for these options
        for (Sig state : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.GOOD_BUT_CHANGED_JAR, Sig.NO_RELEASE_LINE)) {
            Path dir = tmp.resolve("jars-" + state);
            prepare(tools, keys, dir, state);
            Path home = Files.createDirectories(tmp.resolve("home-" + state));
            Path local = Files.createDirectories(tmp.resolve("local-" + state));
            InstallerSandbox sandbox = InstallerSandbox.in(tmp.resolve("sandbox-" + state));
            Path installer = sandbox.hookInstaller(script);
            Map<String, String> environment = new java.util.HashMap<>(sandbox.variables(System.getenv("PATH")));
            environment.putAll(Map.of("VH_SELF", installer.toString(), "VH_VER", tag(), "VH_JARS", dir.toString(),
                    "VH_HOSTS", "claude", "VH_JAVA", fakeJava.toString(), "VH_AUTOSTART", "1", "USERPROFILE", home.toString(),
                    "HOME", home.toString(), "LOCALAPPDATA", local.toString()));
            Path ps1 = extractPart(installer, "#__VERIDGER_HOOK_PS__", "");
            ShellBatch.Result run;
            try {
                run = POWER_SHELL.run(ps1, environment, List.of());
            } finally {
                Files.deleteIfExists(ps1);
            }
            assertThat(sandbox.calls()).as("a refused directory reaches no schtasks: " + state).isEmpty();
            assertThat(run.exitCode()).as(state + ": " + run.output()).isNotZero();
            assertThat(local.resolve("Programs")).as("nothing is installed: " + state).doesNotExist();
            assertThat(run.output()).as(state.toString()).containsAnyOf("is not signed", "is not valid for the Veridger release key",
                    "SHA-256 mismatch for ledger-client-hook.jar", "does not name its release");
        }
    }

    @Test
    @DisplayName("REL-09 install.cmd refuses a jars directory whose SHA256SUMS has no signature, or a signature of another key than the pinned one, before it starts anything (run by cmd.exe)")
    void rel09_installCmdRefusesUnsignedDirectory(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = Path.of(System.getProperty("ledger.docs.root")).resolve("deploy/install.cmd");
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);
        for (Sig state : List.of(Sig.MISSING, Sig.OTHER_KEY)) {
            Path dir = tmp.resolve("jars-" + state);
            prepare(tools, keys, dir, state);
            ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", script.toString(), dir.toString(), "winsw.exe",
                    "driver.jar", "org.postgresql.Driver", "owner", "app", "jdbc:postgresql://127.0.0.1/x").redirectErrorStream(true);
            ChildEnvironment.remove(builder.environment(), "PSModulePath");
            sandbox.apply(builder);
            Process process = builder.start();
            String out;
            try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
                out = processReader.lines().collect(java.util.stream.Collectors.joining("\n"));
            }
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
            assertThat(process.exitValue()).as(state + ": " + out).isNotZero();
            assertThat(out).as(state.toString()).containsAnyOf("is not signed", "is not valid for the Veridger release key");
            assertThat(out).as("nothing of the installer ran: " + state).doesNotContain("render-deploy", "install-default");
        }
        assertThat(sandbox.calls()).as("a refused directory reaches no schtasks").isEmpty();
    }

    @Test
    @DisplayName("REL-15 install.cmd --download, run by cmd.exe with a fake release behind Invoke-HttpsDownload, asks for the version of the script, requests no jar when the signature is missing, forged, of another key, of another release or names none, and downloads the updater that the signed SHA256SUMS lists")
    void rel15_installCmdDownloadPath(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        // the copy: the download function reads the directory FAKE_RELEASE and records the URLs
        String override = """
                function Invoke-HttpsDownload($url, $dest) {\r
                  Add-Content -LiteralPath (Join-Path $env:FAKE_RELEASE '.requests') -Value $url\r
                  $name = $url.Substring($url.LastIndexOf('/') + 1)\r
                  $src = Join-Path $env:FAKE_RELEASE $name\r
                  if (-not (Test-Path -LiteralPath $src)) { throw ('HTTP 404 downloading ' + $name) }\r
                  Copy-Item -LiteralPath $src -Destination $dest -Force\r
                }\r
                """;
        Path script = cmdCopyWithKey("deploy/install.cmd", tmp.resolve("install.cmd"), keys.aPublic, override);

        record Case(Sig sig, Updater updater, String refusal) {
        }
        List<Case> cases = List.of(
                new Case(Sig.MISSING, Updater.NONE, "HTTP 404 downloading SHA256SUMS.sig"),
                new Case(Sig.FORGED, Updater.NONE, "is not valid for the Veridger release key"),
                new Case(Sig.OTHER_KEY, Updater.NONE, "is not valid for the Veridger release key"),
                new Case(Sig.OTHER_RELEASE, Updater.NONE, "belongs to release " + OTHER_TAG + ", not to " + tag()),
                new Case(Sig.NO_RELEASE_LINE, Updater.NONE, "does not name its release"),
                new Case(Sig.GOOD, Updater.LISTED_MISSING, "HTTP 404 downloading veridger-updater.cmd"));
        for (Case each : cases) {
            Path release = tmp.resolve("release-" + each.sig() + "-" + each.updater());
            prepare(tools, keys, release, each.sig(), tag(), each.updater(), "veridger-updater.cmd");
            String out = installPsDownload(script, release, tmp);
            assertThat(out).as(each.sig().toString()).contains(each.refusal()).doesNotContain("verification passed");
            assertThat(requests(release)).as(each.sig().toString()).startsWith("SHA256SUMS", "SHA256SUMS.sig");
            if (each.updater() == Updater.NONE) {
                assertThat(requests(release)).as(each.sig() + ": no jar is asked for").doesNotContain("ledger-cli.jar");
            }
        }
        // the one run through cmd.exe: the version of the script, the folder it makes and the hand-over to PowerShell
        Path good = tmp.resolve("release-good");
        prepare(tools, keys, good, Sig.GOOD, tag(), Updater.LISTED, "veridger-updater.cmd");
        String out = installCmdDownload(script, good, tmp);
        assertThat(out).contains("The signature is valid for release " + tag(), "Signature and SHA-256 verification passed.");
        assertThat(urls(good)).first().isEqualTo(GITHUB + "download/" + tag() + "/SHA256SUMS");
        assertThat(urls(good)).allSatisfy(url -> assertThat(url).startsWith(GITHUB + "download/" + tag() + "/"));
        assertThat(requests(good)).contains("ledger-cli.jar", "veridger-updater.cmd");
        Path notListed = tmp.resolve("release-not-listed");
        prepare(tools, keys, notListed, Sig.GOOD, tag(), Updater.NOT_LISTED, "veridger-updater.cmd");
        assertThat(installPsDownload(script, notListed, tmp)).contains("Signature and SHA-256 verification passed.");
        assertThat(requests(notListed)).doesNotContain("veridger-updater.cmd");
    }

    @Test
    @DisplayName("install.cmd checks the copies of a signed release again in the folder it copied them to (Windows PowerShell with the OpenSSH client, without administrator rights): a release whose files match passes with its host updater, a jar that is not the one of SHA256SUMS, a signature that is missing or of another key, and a host updater beside the script that the release does not list are refused, and nothing is left of a refused copy")
    void theCopiesOfASignedReleaseAreCheckedAgain(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = cmdCopyWithKey("deploy/install.cmd", tmp.resolve("install.cmd"), keys.aPublic, "");
        Path strayUpdater = Files.writeString(tmp.resolve("stray-updater.cmd"), "@echo off\r\n", StandardCharsets.US_ASCII);
        // WinSW and the driver of the copy step: the WinSW of the test joins the known executables, as the key of the test does
        Path winsw = Files.writeString(tmp.resolve("winsw.exe"), "a WinSW that the test knows", StandardCharsets.US_ASCII);
        Path driver = Files.writeString(tmp.resolve("driver.jar"), "a JDBC driver", StandardCharsets.US_ASCII);
        String stageMode = "if ($mode -eq 'stage') {";
        String text = Files.readString(script);
        assertThat(text).contains(stageMode);
        Files.writeString(script, text.replace(stageMode, "$winswSha256['" + digest(Files.readAllBytes(winsw)) + "'] = 'test'\r\n" + stageMode));
        Map<String, String> inputs = Map.of("VI_WINSW", winsw.toString(), "VI_DRIVER", driver.toString());

        record Case(Sig sig, Updater updater, Path scriptUpdater, String refusal) {
        }
        List<Case> cases = List.of(
                new Case(Sig.GOOD, Updater.LISTED, null, null),
                new Case(Sig.GOOD_BUT_CHANGED_JAR, Updater.NONE, null, "SHA-256 mismatch for ledger-cli.jar"),
                new Case(Sig.MISSING, Updater.NONE, null, "The release is not signed"),
                new Case(Sig.OTHER_KEY, Updater.NONE, null, "is not valid for the Veridger release key"),
                new Case(Sig.GOOD, Updater.NONE, strayUpdater, "SHA256SUMS missing entry for veridger-updater.cmd"));
        int n = 0;
        for (Case each : cases) {
            Path release = tmp.resolve("release-" + n);
            prepare(tools, keys, release, each.sig(), tag(), each.updater(), "veridger-updater.cmd");
            Path folder = tmp.resolve("stage-" + n++);
            String out = installCmdStage(script, release, folder, each.scriptUpdater(), inputs);
            if (each.refusal() == null) {
                assertThat(out).as(each.toString()).startsWith("0 ")
                        .contains("The copies of the release files passed the signature and SHA-256 verification again.");
                assertThat(folder.resolve("ledger-cli.jar")).hasSameBinaryContentAs(release.resolve("ledger-cli.jar"));
                assertThat(folder.resolve("veridger-updater.cmd")).hasSameBinaryContentAs(release.resolve("veridger-updater.cmd"));
                assertThat(folder.resolve("SHA256SUMS.sig")).isRegularFile();
                continue;
            }
            assertThat(out).as(each.toString()).startsWith("1 ").contains(each.refusal()).doesNotContain("verification again");
            assertThat(folder).as("nothing is left of a refused copy: " + each).doesNotExist();
        }
    }

    @Test
    @DisplayName("INS-056 install.cmd never uses TEMP/TMP or GetTempFileName across stage, local, and download modes, and restricts elevated work folders strictly to SYSTEM and Administrators")
    void ins056_installCmdStageVerifiesSignatureWithoutTouchingTemp(@TempDir Path tmp) throws Exception {
        String source = Repository.read("deploy/install.cmd");
        String nonCommentCode = source.lines()
                .filter(line -> !line.isBlank()
                        && !line.strip().toLowerCase(java.util.Locale.ROOT).startsWith("rem ")
                        && !line.strip().startsWith("#"))
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(nonCommentCode).doesNotContain("GetTempFileName", "GetTempPath", "%TEMP%", "%TMP%", "$env:TEMP", "$env:TMP");
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = cmdCopyWithKey("deploy/install.cmd", tmp.resolve("install.cmd"), keys.aPublic, "");
        Path winsw = Files.writeString(tmp.resolve("winsw.exe"), "a WinSW that the test knows", StandardCharsets.US_ASCII);
        Path driver = Files.writeString(tmp.resolve("driver.jar"), "a JDBC driver", StandardCharsets.US_ASCII);
        String stageMode = "if ($mode -eq 'stage') {";
        String text = Files.readString(script);
        Files.writeString(script, text.replace(stageMode, "$winswSha256['" + digest(Files.readAllBytes(winsw)) + "'] = 'test'\r\n" + stageMode));

        Path release = tmp.resolve("release");
        prepare(tools, keys, release, Sig.GOOD, tag(), Updater.LISTED, "veridger-updater.cmd");
        Path folder = tmp.resolve("stage-notemp");
        Path tempAsFile = Files.writeString(tmp.resolve("unusable-temp-file"), "not-a-directory", StandardCharsets.US_ASCII);
        // Pointing TEMP and TMP to a regular file lets PowerShell start but makes any %TEMP% or GetTempFileName usage fail immediately
        String out = installCmdStage(script, release, folder, null, Map.of(
                "VI_WINSW", winsw.toString(),
                "VI_DRIVER", driver.toString(),
                "TEMP", tempAsFile.toString(),
                "TMP", tempAsFile.toString()));

        assertThat(out).startsWith("0 ")
                .contains("The copies of the release files passed the signature and SHA-256 verification again.");
        assertThat(Files.readString(tempAsFile)).as("TEMP file was never overwritten or used as a temp dir").isEqualTo("not-a-directory");
        assertThat(folder.resolve("allowed-signers")).doesNotExist();
        assertThat(folder.resolve("ssh-keygen.out")).doesNotExist();
        assertThat(folder.resolve("ssh-keygen.err")).doesNotExist();

        // Local verification mode also succeeds without touching TEMP/TMP
        Path localPs1 = extractInstallPs(script, "");
        try {
            ShellBatch.Result local = POWER_SHELL.run(localPs1, Map.of("VI_SELF", script.toString(), "VI_MODE", "local",
                    "VI_DIR", release.toString(), "TEMP", tempAsFile.toString(), "TMP", tempAsFile.toString()), List.of());
            assertThat(local.exitCode()).as(local.output()).isEqualTo(10);
            assertThat(local.output()).contains("Signature and SHA-256 verification passed.");
            assertThat(Files.readString(tempAsFile)).isEqualTo("not-a-directory");
        } finally {
            Files.deleteIfExists(localPs1);
        }

        // Download mode also creates its download directory under ProgramData and never touches TEMP/TMP
        String override = """
                function Invoke-HttpsDownload($url, $dest) {\r
                  $name = $url.Substring($url.LastIndexOf('/') + 1)\r
                  $src = Join-Path $env:FAKE_RELEASE $name\r
                  if (-not (Test-Path -LiteralPath $src)) { throw ('HTTP 404 downloading ' + $name) }\r
                  Copy-Item -LiteralPath $src -Destination $dest -Force\r
                }\r
                """;
        Path dlScript = cmdCopyWithKey("deploy/install.cmd", tmp.resolve("install-dl.cmd"), keys.aPublic, override);
        ProcessBuilder dlBuilder = new ProcessBuilder("cmd.exe", "/d", "/c", dlScript.toString(), "--download").redirectErrorStream(true);
        dlBuilder.redirectInput(ProcessBuilder.Redirect.from(Path.of("NUL").toFile()));
        ChildEnvironment.put(dlBuilder.environment(), "FAKE_RELEASE", release.toString());
        ChildEnvironment.put(dlBuilder.environment(), "TEMP", tempAsFile.toString());
        ChildEnvironment.put(dlBuilder.environment(), "TMP", tempAsFile.toString());
        ChildEnvironment.remove(dlBuilder.environment(), "PSModulePath");
        InstallerSandbox.in(tmp.resolve("sandbox-dl")).apply(dlBuilder);
        Process dlProc = dlBuilder.start();
        String dlOut;
        try (BufferedReader dlProcReader = dlProc.inputReader(StandardCharsets.UTF_8)) {
            dlOut = dlProcReader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(dlProc.waitFor(180, TimeUnit.SECONDS)).as(dlOut).isTrue();
        assertThat(dlOut).contains("The signature is valid for release " + tag(), "Signature and SHA-256 verification passed.");
        assertThat(Files.readString(tempAsFile)).isEqualTo("not-a-directory");

        // Verify New-WorkFolderSecurity exact SID sets for both elevated and standard-user branches, live New-VerifyWorkFolder ACL,
        // and dangling junction refusal in New-IsolatedFolder
        String helperBlock = extractFunction(source, "Test-PlainItem") + "\r\n"
                + extractFunction(source, "New-WorkFolderSecurity") + "\r\n"
                + extractFunction(source, "Test-IsolatedFolder") + "\r\n"
                + extractFunction(source, "New-IsolatedFolder") + "\r\n"
                + extractFunction(source, "New-VerifyWorkFolder") + "\r\n";
        Path danglingTarget = tmp.resolve("missing-junction-target");
        Path danglingLink = tmp.resolve("dangling-verify-link");
        DirectoryLinks.createDirectoryLink(danglingLink, danglingTarget);
        try {
            Path probe = Files.writeString(tmp.resolve("install-acl-probe.ps1"),
                    helperBlock
                            + "$userSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User\r\n"
                            + "$elev = New-WorkFolderSecurity $true $userSid\r\n"
                            + "$elevSids = @($elev.Security.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "Write-Output ('ELEV_PROTECTED=' + $elev.Security.AreAccessRulesProtected + ';ELEV_OWNER=' + $elev.Owner.Value + ';ELEV_SIDS=' + $elevSids + ';USER_SID=' + $userSid.Value)\r\n"
                            + "$std = New-WorkFolderSecurity $false $userSid\r\n"
                            + "$stdSids = @($std.Security.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "Write-Output ('STD_PROTECTED=' + $std.Security.AreAccessRulesProtected + ';STD_OWNER=' + $std.Owner.Value + ';STD_SIDS=' + $stdSids)\r\n"
                            + "$isAdmin = (New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())).IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)\r\n"
                            + "$w = New-VerifyWorkFolder\r\n"
                            + "try {\r\n"
                            + "  $acl = Get-Acl -LiteralPath $w\r\n"
                            + "  $liveOwner = $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value\r\n"
                            + "  $liveSids = @($acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "  Write-Output ('LIVE_ADMIN=' + $isAdmin + ';LIVE_PROTECTED=' + $acl.AreAccessRulesProtected + ';LIVE_OWNER=' + $liveOwner + ';LIVE_SIDS=' + $liveSids)\r\n"
                            + "} finally { Remove-Item -Recurse -Force -LiteralPath $w -ErrorAction SilentlyContinue }\r\n"
                            + "try {\r\n"
                            + "  $null = New-IsolatedFolder '" + danglingLink.toString().replace("'", "''") + "'\r\n"
                            + "  Write-Output 'DANGLING=UNEXPECTED_PASS'\r\n"
                            + "} catch {\r\n"
                            + "  Write-Output ('DANGLING_ERR=' + $_.Exception.Message)\r\n"
                            + "}\r\n",
                    StandardCharsets.UTF_8);
            String probeOut = powershellRun(probe, "acl", "unused", "unused", null);
            assertThat(probeOut).startsWith("0 ");
            String userSid = extractToken(probeOut, "USER_SID=");
            assertThat(probeOut).contains("ELEV_PROTECTED=True;ELEV_OWNER=S-1-5-32-544;ELEV_SIDS=S-1-5-18,S-1-5-32-544;");
            assertThat(extractToken(probeOut, "ELEV_SIDS=")).doesNotContain(userSid);
            String expectedStdSids = java.util.stream.Stream.of("S-1-5-18", userSid).sorted()
                    .collect(java.util.stream.Collectors.joining(","));
            assertThat(probeOut).contains("STD_PROTECTED=True;STD_OWNER=" + userSid + ";STD_SIDS=" + expectedStdSids);
            boolean liveAdmin = Boolean.parseBoolean(extractToken(probeOut, "LIVE_ADMIN="));
            String expectedLiveOwner = liveAdmin ? "S-1-5-32-544" : userSid;
            String expectedLiveSids = liveAdmin ? "S-1-5-18,S-1-5-32-544" : expectedStdSids;
            assertThat(probeOut).contains("LIVE_PROTECTED=True;LIVE_OWNER=" + expectedLiveOwner + ";LIVE_SIDS=" + expectedLiveSids);
            assertThat(probeOut).contains("DANGLING_ERR=").contains("exists already").doesNotContain("DANGLING=UNEXPECTED_PASS");
        } finally {
            Files.deleteIfExists(danglingLink);
        }
    }

    @Test
    @DisplayName("INS-057 install.cmd refuses unsigned downgrade TOCTOU when SHA256SUMS and SHA256SUMS.sig are removed from --jars between :verify_local and :stage")
    void ins057_installCmdRefusesSignedToUnsignedDowngradeBetweenVerifyAndStage(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = cmdCopyWithKey("deploy/install.cmd", tmp.resolve("install.cmd"), keys.aPublic, "");
        Path winsw = Files.writeString(tmp.resolve("winsw.exe"), "a WinSW that the test knows", StandardCharsets.US_ASCII);
        Path driver = Files.writeString(tmp.resolve("driver.jar"), "a JDBC driver", StandardCharsets.US_ASCII);
        String stageMode = "if ($mode -eq 'stage') {";
        String text = Files.readString(script);
        Files.writeString(script, text.replace(stageMode, "$winswSha256['" + digest(Files.readAllBytes(winsw)) + "'] = 'test'\r\n" + stageMode));

        // Use a long path exceeding standard Windows TEMP length so any 120-column PowerShell error line wrapping would split the message
        Path release = tmp.resolve("standard-windows-temp-length-directory-segment-0123456789/appdata-local-temp/signed-local");
        prepare(tools, keys, release, Sig.GOOD, tag(), Updater.NONE, "veridger-updater.cmd");

        // Build a harness from the real install.cmd that runs :verify_local, simulates an attacker deleting SHA256SUMS +
        // SHA256SUMS.sig and swapping ledger-cli.jar before :stage, then calls :stage.
        List<String> lines = Files.readAllLines(script, StandardCharsets.UTF_8);
        int verifyStart = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (":verify_local".equals(lines.get(i))) {
                verifyStart = i;
                break;
            }
        }
        assertThat(verifyStart).isPositive();
        String currentSid = powershell(Files.writeString(tmp.resolve("sid.ps1"),
                "[System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value\r\n"), "x", tmp, tmp)
                .replaceFirst("^0\\s+", "");
        List<String> harnessLines = new ArrayList<>(List.of(
                "@echo off",
                "setlocal EnableExtensions DisableDelayedExpansion",
                "set \"VI_STAGE_OWNER=" + currentSid + "\"",
                "set \"__APPDIR__=\"",
                "set \"VI_SYS32=%__APPDIR__:~0,-1%\"",
                "for %%I in (\"%VI_SYS32%\\..\") do set \"SystemRoot=%%~fI\"",
                "set \"windir=%SystemRoot%\"",
                "set \"DL_DIR=\"",
                "set \"SCRIPT_DIR=" + tmp.resolve("script") + "\\\"",
                "call :verify_local || (echo VERIFY_FAILED & exit /b 2)",
                "echo AFTER_VERIFY_SIGNED=%VI_SIGNED_LOCAL%",
                "del /f /q \"%JARS_ARG%\\SHA256SUMS\" \"%JARS_ARG%\\SHA256SUMS.sig\" || exit /b 3",
                "echo tampered>\"%JARS_ARG%\\ledger-cli.jar\"",
                "call :stage || (call :unstage & echo DOWNGRADE_REFUSED & exit /b 1)",
                "echo STAGE_UNEXPECTEDLY_PASSED",
                "call :unstage",
                "exit /b 0"));
        harnessLines.addAll(lines.subList(verifyStart, lines.size()));
        Path harness = Files.writeString(tmp.resolve("downgrade-harness.cmd"),
                String.join("\r\n", harnessLines) + "\r\n", StandardCharsets.UTF_8);
        Files.createDirectories(tmp.resolve("script"));

        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c", harness.toString())
                .redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "VI_SELF", harness.toString());
        ChildEnvironment.put(builder.environment(), "JARS_ARG", release.toString());
        ChildEnvironment.put(builder.environment(), "WINSW_ARG", winsw.toString());
        ChildEnvironment.put(builder.environment(), "DRV_JAR_ARG", driver.toString());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        InstallerSandbox.in(tmp.resolve("sandbox")).apply(builder);
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();

        assertThat(process.exitValue()).as(out).isEqualTo(1);
        assertThat(out).contains("AFTER_VERIFY_SIGNED=1", "has no SHA256SUMS: the release is not installed", "DOWNGRADE_REFUSED")
                .doesNotContain("STAGE_UNEXPECTEDLY_PASSED");
    }

    @Test
    @DisplayName("install-hook.cmd never calls GetTempFileName or writes into TEMP/TMP and uses an ACL-protected isolated work folder")
    void installHookCmdNeverUsesTempAndUsesIsolatedAclWorkFolder(@TempDir Path tmp) throws Exception {
        String source = Repository.read("deploy/install-hook.cmd");
        assertThat(source).doesNotContain("GetTempFileName").doesNotContain("$env:TEMP").doesNotContain("$env:TMP");
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");

        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.ofClass(tools);
        Path script = cmdCopyWithKey("deploy/install-hook.cmd", tmp.resolve("install-hook.cmd"), keys.aPublic, "");
        Path dir = tmp.resolve("jars-isolated");
        prepare(tools, keys, dir, Sig.GOOD);
        Path fakeJava = Files.writeString(tmp.resolve("fake-java.cmd"), "@echo off\r\necho " + ATTESTATION + "\r\n",
                StandardCharsets.US_ASCII);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        // Point TEMP/TMP to a regular file so any attempt to create a directory or file under %TEMP% fails immediately
        Path unusableTemp = Files.writeString(tmp.resolve("unusable-temp-file"), "not-a-directory", StandardCharsets.UTF_8);
        InstallerSandbox sandbox = InstallerSandbox.in(tmp.resolve("sandbox"));
        Path runner = Files.writeString(tmp.resolve("run-hook.cmd"), "@echo off\r\nchcp 65001>nul\r\ncall \""
                + sandbox.hookInstaller(script)
                + "\" --hosts=claude --jars=\"" + dir + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "USERPROFILE", home.toString());
        ChildEnvironment.put(builder.environment(), "HOME", home.toString());
        ChildEnvironment.put(builder.environment(), "LOCALAPPDATA", local.toString());
        ChildEnvironment.put(builder.environment(), "TEMP", unusableTemp.toString());
        ChildEnvironment.put(builder.environment(), "TMP", unusableTemp.toString());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        sandbox.apply(builder);

        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
        assertThat(process.exitValue()).as(out).isZero();
        assertThat(local.resolve("Programs/veridger-hook/local/ledger-client-hook.jar")).isRegularFile();
        // Work folder is cleaned up in finally
        try (var children = Files.list(local)) {
            assertThat(children.map(p -> p.getFileName().toString()))
                    .noneMatch(name -> name.startsWith("veridger-hook-work-"));
        }

        // Verify New-WorkFolderSecurity exact SID sets for elevated (SYSTEM + Administrators only, excluding personal SID) and
        // standard-user branches, live New-HookWorkFolder ACL, and refusal of a dangling junction at LOCALAPPDATA
        String hookHelpers = extractFunction(source, "Test-PlainItem") + "\r\n"
                + extractFunction(source, "New-WorkFolderSecurity") + "\r\n"
                + extractFunction(source, "New-HookWorkFolder") + "\r\n";
        Path danglingParentTarget = tmp.resolve("missing-localappdata-target");
        Path danglingParent = tmp.resolve("dangling-localappdata");
        DirectoryLinks.createDirectoryLink(danglingParent, danglingParentTarget);
        try {
            Path probe = Files.writeString(tmp.resolve("acl-probe.ps1"),
                    "$env:LOCALAPPDATA = '" + local.toString().replace("'", "''") + "'\r\n"
                            + hookHelpers
                            + "$userSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User\r\n"
                            + "$elev = New-WorkFolderSecurity $true $userSid\r\n"
                            + "$elevSids = @($elev.Security.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "Write-Output ('ELEV_PROTECTED=' + $elev.Security.AreAccessRulesProtected + ';ELEV_OWNER=' + $elev.Owner.Value + ';ELEV_SIDS=' + $elevSids + ';USER_SID=' + $userSid.Value)\r\n"
                            + "$std = New-WorkFolderSecurity $false $userSid\r\n"
                            + "$stdSids = @($std.Security.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "Write-Output ('STD_PROTECTED=' + $std.Security.AreAccessRulesProtected + ';STD_OWNER=' + $std.Owner.Value + ';STD_SIDS=' + $stdSids)\r\n"
                            + "$isAdmin = (New-Object System.Security.Principal.WindowsPrincipal([System.Security.Principal.WindowsIdentity]::GetCurrent())).IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)\r\n"
                            + "$w = New-HookWorkFolder\r\n"
                            + "try {\r\n"
                            + "  $acl = Get-Acl -LiteralPath $w\r\n"
                            + "  $owner = $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value\r\n"
                            + "  $sids = @($acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ','\r\n"
                            + "  Write-Output ('LIVE_ADMIN=' + $isAdmin + ';PROTECTED=' + $acl.AreAccessRulesProtected + ';OWNER=' + $owner + ';SIDS=' + $sids + ';DIR=' + $w)\r\n"
                            + "} finally { Remove-Item -Recurse -Force -LiteralPath $w -ErrorAction SilentlyContinue }\r\n"
                            + "if (-not $isAdmin) {\r\n"
                            + "  $env:LOCALAPPDATA = '" + danglingParent.toString().replace("'", "''") + "'\r\n"
                            + "  try {\r\n"
                            + "    $null = New-HookWorkFolder\r\n"
                            + "    Write-Output 'DANGLING_PARENT=UNEXPECTED_PASS'\r\n"
                            + "  } catch {\r\n"
                            + "    Write-Output ('DANGLING_PARENT_ERR=' + $_.Exception.Message)\r\n"
                            + "  }\r\n"
                            + "}\r\n",
                    StandardCharsets.UTF_8);
            String probeOut = powershellRun(probe, "acl", "unused", "unused", null);
            assertThat(probeOut).startsWith("0 ");
            String userSid = extractToken(probeOut, "USER_SID=");
            assertThat(probeOut).contains("ELEV_PROTECTED=True;ELEV_OWNER=S-1-5-32-544;ELEV_SIDS=S-1-5-18,S-1-5-32-544;");
            assertThat(extractToken(probeOut, "ELEV_SIDS=")).doesNotContain(userSid);
            String expectedStdSids = java.util.stream.Stream.of("S-1-5-18", userSid).sorted()
                    .collect(java.util.stream.Collectors.joining(","));
            assertThat(probeOut).contains("STD_PROTECTED=True;STD_OWNER=" + userSid + ";STD_SIDS=" + expectedStdSids);
            boolean liveAdmin = Boolean.parseBoolean(extractToken(probeOut, "LIVE_ADMIN="));
            String expectedLiveOwner = liveAdmin ? "S-1-5-32-544" : userSid;
            String expectedLiveSids = liveAdmin ? "S-1-5-18,S-1-5-32-544" : expectedStdSids;
            assertThat(probeOut).contains("PROTECTED=True;OWNER=" + expectedLiveOwner + ";SIDS=" + expectedLiveSids + ";DIR=");
            if (!liveAdmin) {
                assertThat(probeOut).contains("DANGLING_PARENT_ERR=").contains("is a link or junction")
                        .doesNotContain("DANGLING_PARENT=UNEXPECTED_PASS");
            }
        } finally {
            Files.deleteIfExists(danglingParent);
        }

        // Verify a directory junction on --jars is rejected by Test-PlainItem
        Path targetDir = Files.createDirectories(tmp.resolve("junction-target"));
        Path junction = tmp.resolve("jars-junction");
        DirectoryLinks.createDirectoryLink(junction, targetDir);
        try {
            Path runnerJunc = Files.writeString(tmp.resolve("run-junc.cmd"), "@echo off\r\nchcp 65001>nul\r\ncall \""
                    + sandbox.hookInstaller(script)
                    + "\" --hosts=claude --jars=\"" + junction + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
            ProcessBuilder juncBuilder = new ProcessBuilder("cmd.exe", "/d", "/c", runnerJunc.toString()).redirectErrorStream(true);
            ChildEnvironment.put(juncBuilder.environment(), "USERPROFILE", home.toString());
            ChildEnvironment.put(juncBuilder.environment(), "HOME", home.toString());
            ChildEnvironment.put(juncBuilder.environment(), "LOCALAPPDATA", local.toString());
            ChildEnvironment.remove(juncBuilder.environment(), "PSModulePath");
            sandbox.apply(juncBuilder);
            Process juncProc = juncBuilder.start();
            String juncOut;
            try (BufferedReader juncProcReader = juncProc.inputReader(StandardCharsets.UTF_8)) {
                juncOut = juncProcReader.lines().collect(java.util.stream.Collectors.joining("\n"));
            }
            assertThat(juncProc.waitFor(120, TimeUnit.SECONDS)).as(juncOut).isTrue();
            assertThat(juncProc.exitValue()).as(juncOut).isNotZero();
            assertThat(juncOut).contains("is a link or junction");
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    private static String extractFunction(String source, String functionName) {
        Matcher matcher = Pattern.compile("(?ms)^function " + Pattern.quote(functionName) + "\\b.*?^}").matcher(source);
        assertThat(matcher.find()).as("function %s", functionName).isTrue();
        return matcher.group();
    }

    private static String extractToken(String text, String prefix) {
        int start = text.indexOf(prefix);
        assertThat(start).as("token %s in: %s", prefix, text).isNotNegative();
        int valueStart = start + prefix.length();
        int end = text.length();
        for (char delimiter : new char[] { ';', '\r', '\n' }) {
            int pos = text.indexOf(delimiter, valueStart);
            if (pos >= 0 && pos < end) {
                end = pos;
            }
        }
        return text.substring(valueStart, end).strip();
    }

    private static Path extractInstallPs(Path script, String preamble) throws IOException {
        return extractPart(script, "#__VERIDGER_INSTALL_PS__", preamble);
    }

    /** The PowerShell part of a batch script, after its marker line, in a file beside it that starts with {@code preamble}. */
    private static Path extractPart(Path script, String marker, String preamble) throws IOException {
        String content = Files.readString(script, StandardCharsets.UTF_8);
        int idx = content.indexOf(marker);
        assertThat(idx).as("PowerShell marker in %s", script).isGreaterThanOrEqualTo(0);
        Path ps1 = script.resolveSibling(script.getFileName() + "." + java.util.UUID.randomUUID() + ".ps1");
        Files.writeString(ps1, preamble + content.substring(idx + marker.length()), StandardCharsets.UTF_8);
        return ps1;
    }

    /** The PowerShell part of a copy of install.cmd in its mode {@code stage}; the folder gets the account of the test as owner. */
    private static String installCmdStage(Path script, Path release, Path folder, Path scriptUpdater, Map<String, String> inputs)
            throws Exception {
        Path ps1 = extractInstallPs(script,
                "$env:VI_STAGE_OWNER = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value\r\n");
        try {
            Map<String, String> environment = new java.util.LinkedHashMap<>();
            environment.put("VI_SELF", script.toString());
            environment.put("VI_MODE", "stage");
            environment.put("VI_DIR", release.toString());
            environment.put("VI_STAGE", folder.toString());
            environment.putAll(inputs);
            if (scriptUpdater != null) {
                environment.put("VI_UPDATER", scriptUpdater.toString());
            }
            return POWER_SHELL.run(ps1, environment, List.of()).codeAndOutput();
        } finally {
            Files.deleteIfExists(ps1);
        }
    }

    /** Runs {@code install.cmd --download} with the fake release; stdin is empty, so that the prompts that follow do not wait. */
    private static String installCmdDownload(Path script, Path release, Path tmp) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", script.toString(), "--download").redirectErrorStream(true);
        builder.redirectInput(ProcessBuilder.Redirect.from(Path.of("NUL").toFile()));
        ChildEnvironment.put(builder.environment(), "FAKE_RELEASE", release.toString());
        ChildEnvironment.put(builder.environment(), "TEMP",
                Files.createDirectories(tmp.resolve("temp-" + release.getFileName())).toString());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        InstallerSandbox.in(tmp.resolve("sandbox-" + release.getFileName())).apply(builder);
        Process process = builder.start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(process.waitFor(180, TimeUnit.SECONDS)).as(out).isTrue();
        return out;
    }

    /**
     * The PowerShell part of a copy of install.cmd in its mode {@code download}, as the batch part starts it: the version of the
     * script ({@link #tag()}) and a download folder that is not there yet. The batch part itself has its run in REL-15.
     */
    private static String installPsDownload(Path script, Path release, Path tmp) throws IOException {
        Path ps1 = extractInstallPs(script, "");
        try {
            return POWER_SHELL.run(ps1, Map.of("VI_SELF", script.toString(), "VI_MODE", "download", "VI_VER", tag(),
                    "VI_DIR", tmp.resolve("download-" + release.getFileName()).toString(), "FAKE_RELEASE", release.toString()),
                    List.of()).output();
        } finally {
            Files.deleteIfExists(ps1);
        }
    }

    private static String powershell(Path harness, String mode, Path first, Object second) {
        return powershellRun(harness, mode, first.toString(), second.toString(), null);
    }

    private static String powershell(Path harness, String mode, Path first, Path second, Path third) {
        return powershellRun(harness, mode, first.toString(), second.toString(), third.toString());
    }

    private static String powershellRun(Path harness, String mode, String first, String second, String third) {
        List<String> args = new ArrayList<>(List.of(mode, first, second));
        if (third != null) {
            args.add(third);
        }
        return POWER_SHELL.run(harness, Map.of(), args).codeAndOutput();
    }

    // ---- the tools of the test --------------------------------------------------------------------------------------

    /** Two key pairs made by ssh-keygen in a directory of the class; the private keys stay there. */
    private record Keys(Path a, Path b, String aPublic) {

        /** The key pairs of the class, made by the first test that asks for them. */
        static Keys ofClass(Tools tools) throws Exception {
            synchronized (ReleaseSignatureScriptsTest.class) {
                if (classKeys == null) {
                    classKeys = make(tools, Files.createDirectories(classTmp.resolve("keys")));
                }
                return classKeys;
            }
        }

        private static Keys make(Tools tools, Path dir) throws Exception {
            Path a = dir.resolve("key-a");
            Path b = dir.resolve("key-b");
            tools.keygen(a);
            tools.keygen(b);
            String pub = Files.readString(Path.of(a + ".pub")).strip();
            return new Keys(a, b, pub.substring(0, pub.lastIndexOf(' ')) + " veridger-release-signing");
        }
    }

    /** The ssh-keygen and the shell of the host that runs the test; a test is skipped when one of them is missing. */
    private record Tools(String sshKeygen, String sh) {

        /** The tools of a test of a shell script. */
        static Tools require() {
            Tools tools = requireKeygen();
            Assumptions.assumeTrue(tools.sh != null, "needs a POSIX sh on the PATH");
            return tools;
        }

        /** The ssh-keygen only, for the tests of the Windows scripts. */
        static Tools requireKeygen() {
            String keygen = onPath("ssh-keygen");
            Assumptions.assumeTrue(keygen != null, "needs ssh-keygen on the PATH");
            return new Tools(keygen, onPath("sh"));
        }

        void keygen(Path key) throws Exception {
            Process process = new ProcessBuilder(sshKeygen, "-q", "-t", "ed25519", "-N", "", "-C", "test-key", "-f", key.toString())
                    .redirectErrorStream(true).start();
            String out = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(process.getInputStream().readAllBytes())).toString();
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
            assertThat(process.exitValue()).as(out).isZero();
        }

        /** {@code ssh-keygen -Y sign -n <namespace>} of a copy of the file; the signature file is returned. */
        Path sign(Path key, String namespace, Path file, Path signature) throws Exception {
            Path copy = Files.copy(file, signature.resolveSibling(signature.getFileName() + ".data"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Process process = new ProcessBuilder(sshKeygen, "-Y", "sign", "-f", key.toString(), "-n", namespace, copy.toString())
                    .redirectErrorStream(true).start();
            String out = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(process.getInputStream().readAllBytes())).toString();
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
            assertThat(process.exitValue()).as(out).isZero();
            Files.move(Path.of(copy + ".sig"), signature, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return signature;
        }

        /** Runs {@code sh <args>} with the given environment on top of the one of the test; the exit code and the output. */
        String runShell(Path directory, Map<String, String> environment, String... args) throws Exception {
            List<String> command = new ArrayList<>();
            command.add(sh);
            command.addAll(List.of(args));
            ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
            ChildEnvironment.putAll(builder.environment(), environment);
            Process process = builder.start();
            String out;
            try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
                out = processReader.lines().collect(java.util.stream.Collectors.joining("\n")).strip();
            }
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
            return process.exitValue() + " " + out;
        }
    }

    private static String onPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) {
            return null;
        }
        for (String directory : path.split(Pattern.quote(File.pathSeparator))) {
            for (String suffix : List.of("", ".exe")) {
                Path candidate = Path.of(directory.isBlank() ? "." : directory).resolve(name + suffix);
                if (Files.isRegularFile(candidate)) {
                    return candidate.toString();
                }
            }
        }
        return null;
    }
}
