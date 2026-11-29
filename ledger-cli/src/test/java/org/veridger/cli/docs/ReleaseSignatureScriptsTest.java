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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * D-0026 / T-0039: the install and update scripts pin the version of the release they belong to and verify the SSH signature
 * of {@code SHA256SUMS} before they use a hash of it. The test makes its own keys and signatures with {@code ssh-keygen}
 * (a test is skipped where there is none), and it never replaces the pinned key through the environment or an option, because
 * the scripts have no such way: it runs a copy of a script whose pinned key line is the key of the test, or it runs the
 * function of the script on its own.
 */
class ReleaseSignatureScriptsTest {

    private static final String PINNED_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMwXPecEmD+oL8mOuhU1jw/W8NfuE2eX6fmxobuyog+u"
            + " veridger-release-signing";
    private static final String FINGERPRINT = "SHA256:KMPvMxLvKnKWh44CAbUouQd5pyuV4+UzdkmBmUo2n4Q";
    private static final String NAMESPACE = "veridger-release";
    private static final List<String> SHELL = List.of("deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh");
    private static final List<String> CMD = List.of("deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd");
    private static final String ATTESTATION = "{\"hookSpecificOutput\":{\"updatedInput\":{\"_hostAttestation\":"
            + "\"ala4.Y2xhdWRlOmluc3RhbGwtc21va2U.AAAA\"}}}";

    // ---- the pinned version -------------------------------------------------------------------------------------------

    private static String rootVersion() {
        Matcher m = Pattern.compile("(?m)^version = \"([0-9]+\\.[0-9]+\\.[0-9]+)\"$").matcher(Repository.read("build.gradle.kts"));
        assertThat(m.find()).as("version of build.gradle.kts").isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("REL-01 (D-0026) the four installers default to the release they belong to, the version of the root build, and not to latest: a release branch that changes the version and not the scripts fails here")
    void rel01_installersPinTheVersionOfTheRelease() {
        String tag = "v" + rootVersion();
        assertThat(Repository.read("deploy/install.sh")).contains("\nVERSION=" + tag + "\n").doesNotContain("\nVERSION=latest\n");
        assertThat(Repository.read("deploy/install-hook.sh")).contains("\nVERSION=" + tag + "\n")
                .doesNotContain("\nVERSION=latest\n");
        assertThat(Repository.read("deploy/install.cmd")).contains("if \"%VI_VER%\"==\"\" set \"VI_VER=" + tag + "\"")
                .doesNotContain("set \"VI_VER=latest\"");
        assertThat(Repository.read("deploy/install-hook.cmd")).contains("set \"VH_VER=" + tag + "\"")
                .doesNotContain("set \"VH_VER=latest\"");
    }

    // ---- the pinned key ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("REL-02 every script, the Java verifier and the guides pin the same release key, one literal per script, with no option, environment variable or flag that replaces or skips the check")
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
    }

    @Test
    @DisplayName("REL-03 each script verifies the signature before it reads a digest of SHA256SUMS or downloads a jar, and a failed check stops it")
    void rel03_signatureComesBeforeTheDigests() {
        assertBefore("deploy/install.sh", "reason=$(verify_release_signature \"$TMP_JARS/SHA256SUMS\"",
                "curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 \"$BASE_URL/$asset\"");
        assertBefore("deploy/install-hook.sh", "reason=$(verify_release_signature \"$TMP_DIR/SHA256SUMS\"",
                "curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 \"$BASE_URL/$f\"");
        assertBefore("deploy/veridger-updater.sh", "reason=$(verify_release_signature \"$WORK/SHA256SUMS\"",
                "manifest_hash=$(lookup_manifest_hash");
        assertBefore("deploy/install.cmd", "Test-ReleaseSignature (Join-Path $dir 'SHA256SUMS')", "foreach ($f in $serverJars) { Invoke-HttpsDownload");
        assertBefore("deploy/install-hook.cmd", "Test-ReleaseSignature (Join-Path $tmp 'SHA256SUMS')", "Test-Sha256Entries (Join-Path $tmp 'SHA256SUMS')");
        assertBefore("deploy/veridger-updater.cmd", "Test-ReleaseSignature $sumsFile $sigFile", "foreach ($l in Get-Content -LiteralPath $sumsFile)");
        for (String script : List.of("deploy/install.sh", "deploy/install-hook.sh")) {
            assertThat(Repository.read(script)).as(script)
                    .contains("|| die \"$reason\"", "|| die \"failed to download SHA256SUMS.sig");
        }
        assertThat(Repository.read("deploy/veridger-updater.sh")).contains("|| fail_and_cleanup \"$TARGET_VER\" \"$reason\"");
    }

    private static void assertBefore(String script, String first, String second) {
        String text = Repository.read(script);
        int a = text.indexOf(first);
        int b = text.indexOf(second);
        assertThat(a).as("%s: %s", script, first).isNotNegative();
        assertThat(b).as("%s: %s", script, second).isNotNegative();
        assertThat(a).as("%s: the signature before %s", script, second).isLessThan(b);
    }

    // ---- the function of the shell scripts ------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install.sh", "deploy/install-hook.sh", "deploy/veridger-updater.sh" })
    @DisplayName("REL-04 verify_release_signature of each shell script accepts the signature of the pinned key and refuses no signature, an empty or forged one, the key or namespace of another, a changed manifest and a host without ssh-keygen")
    void rel04_shellFunctionMatrix(String script, @TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.make(tools, tmp);
        Path sums = tmp.resolve("SHA256SUMS");
        Files.writeString(sums, "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\n");
        Path good = tools.sign(keys.a, NAMESPACE, sums, tmp.resolve("good.sig"));
        Path otherKey = tools.sign(keys.b, NAMESPACE, sums, tmp.resolve("other-key.sig"));
        Path otherNamespace = tools.sign(keys.a, "other-namespace", sums, tmp.resolve("other-ns.sig"));
        Path empty = Files.write(tmp.resolve("empty.sig"), new byte[0]);
        Path forged = forge(good, tmp.resolve("forged.sig"));
        Path changed = Files.writeString(tmp.resolve("changed"), Files.readString(sums).replace('1', '2'));

        String text = Repository.read(script);
        int start = text.indexOf("\nverify_release_signature() {");
        int end = text.indexOf("\n}\n", start);
        assertThat(start).as("function in " + script).isPositive();
        Path harness = Files.writeString(tmp.resolve("harness.sh"), "RELEASE_SIGNING_KEY='" + keys.aPublic + "'\n"
                + text.substring(start + 1, end + 3)
                + "[ -z \"${3:-}\" ] || PATH=/nonexistent\n"
                + "reason=$(verify_release_signature \"$1\" \"$2\") && echo PASS || { echo \"FAIL:$reason\"; exit 1; }\n");

        assertThat(run(tools, harness, tmp, sums, good)).isEqualTo("0 PASS");
        assertThat(run(tools, harness, tmp, sums, tmp.resolve("missing.sig"))).startsWith("1 FAIL:the release is not signed");
        assertThat(run(tools, harness, tmp, sums, empty)).startsWith("1 FAIL:the release is not signed");
        for (Path bad : List.of(forged, otherKey, otherNamespace)) {
            assertThat(run(tools, harness, tmp, sums, bad)).as(bad.getFileName().toString())
                    .startsWith("1 FAIL:the signature of SHA256SUMS is not valid for the Veridger release key");
        }
        assertThat(run(tools, harness, tmp, changed, good))
                .startsWith("1 FAIL:the signature of SHA256SUMS is not valid for the Veridger release key");
        assertThat(tools.runShell(tmp, Map.of(), harness.toString(), sums.toString(), good.toString(), "no-path"))
                .startsWith("1 FAIL:ssh-keygen (OpenSSH 8.0 or newer) is required");
    }

    private static String run(Tools tools, Path harness, Path tmp, Path sums, Path sig) throws Exception {
        return tools.runShell(tmp, Map.of(), harness.toString(), sums.toString(), sig.toString());
    }

    // ---- install.sh and install-hook.sh, whole, against a fake release ----------------------------------------------

    /** A release in a directory: three server jars and two hook jars, SHA256SUMS of them and the given signature. */
    private record Release(Path dir, Path sums) {

        static Release make(Path dir) throws IOException {
            Files.createDirectories(dir);
            StringBuilder lines = new StringBuilder();
            for (String name : List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar", "ledger-client-hook.jar",
                    "ledger-hook-resident.jar")) {
                byte[] content = ("content of " + name).getBytes(StandardCharsets.US_ASCII);
                Files.write(dir.resolve(name), content);
                try {
                    lines.append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))).append("  ")
                            .append(name).append('\n');
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                }
            }
            Path sums = Files.writeString(dir.resolve("SHA256SUMS"), lines.toString());
            return new Release(dir, sums);
        }
    }

    /**
     * The copy of a script that a test runs: its pinned key is the key of the test, and a curl that serves the directory of the
     * environment variable FAKE_RELEASE (and, for the hook installer, a python3 that does nothing) come as shell functions, which
     * go before every program of the PATH. The scripts themselves have no such seam: only this copy has it.
     */
    private static Path copyWithKey(String script, Path to, String key) throws IOException {
        String text = Repository.read(script);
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
                "  echo \"$name\" >> \"$FAKE_RELEASE/.requests\"",
                "  [ -f \"$FAKE_RELEASE/$name\" ] || return 22",
                "  cp \"$FAKE_RELEASE/$name\" \"$out\"",
                "}",
                "python3() { return 0; }", "");
        assertThat(replaced).contains("\nset -eu\n");
        return Files.writeString(to, replaced.replaceFirst("\nset -eu\n", Matcher.quoteReplacement("\n" + seam)));
    }

    /** A java that prints the answer of the resident hook; the scripts run it by the path they are given with --java. */
    private static Path fakeJava(Path dir) throws IOException {
        Path java = Files.writeString(Files.createDirectories(dir).resolve("fake-java"), "#!/bin/sh\necho '" + ATTESTATION + "'\n");
        java.toFile().setExecutable(true);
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

    private static List<String> requests(Path release) throws IOException {
        Path file = release.resolve(".requests");
        return Files.exists(file) ? Files.readAllLines(file) : List.of();
    }

    @Test
    @DisplayName("REL-05 (D-0026) install.sh downloads the signature first and installs nothing when it is missing, forged, of another key or namespace, or when SHA256SUMS changed; a signed release goes on to the hash check, which refuses a changed jar")
    void rel05_installShAgainstAFakeRelease(@TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.make(tools, tmp);
        Path script = copyWithKey("deploy/install.sh", tmp.resolve("install.sh"), keys.aPublic);
        Path release = tmp.resolve("release");
        String signed = installShOutcome(tools, keys, script, release, tmp, Sig.GOOD);
        assertThat(signed).startsWith("1 ").contains("downloading Veridger release artifacts", "an option is missing");
        assertThat(requests(release)).startsWith("SHA256SUMS", "SHA256SUMS.sig", "ledger-cli.jar");

        for (Sig bad : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.CHANGED_SUMS)) {
            Path fresh = tmp.resolve("release-" + bad);
            String out = installShOutcome(tools, keys, script, fresh, tmp, bad);
            assertThat(out).as(bad.toString()).startsWith("1 ");
            assertThat(out).as(bad.toString()).contains(bad == Sig.MISSING ? "failed to download SHA256SUMS.sig"
                    : "the signature of SHA256SUMS is not valid for the Veridger release key");
            assertThat(requests(fresh)).as(bad.toString()).doesNotContain("ledger-cli.jar");
        }
        Path tampered = tmp.resolve("release-jar");
        String out = installShOutcome(tools, keys, script, tampered, tmp, Sig.GOOD_BUT_CHANGED_JAR);
        assertThat(out).startsWith("1 ").contains("SHA-256 verification failed for ledger-cli.jar");
    }

    private enum Sig { GOOD, MISSING, FORGED, OTHER_KEY, OTHER_NAMESPACE, CHANGED_SUMS, GOOD_BUT_CHANGED_JAR }

    /** Makes the release of a case in {@code release} and returns the exit code and output of {@code script} against it. */
    private static String installShOutcome(Tools tools, Keys keys, Path script, Path release, Path tmp, Sig sig) throws Exception {
        prepare(tools, keys, release, sig);
        Path java = fakeJava(release.getParent().resolve("java-" + release.getFileName()));
        return tools.runShell(tmp, Map.of("FAKE_RELEASE", posix(release)), script.toString(), "--java=" + posix(java));
    }

    private static void prepare(Tools tools, Keys keys, Path release, Sig sig) throws Exception {
        Release made = Release.make(release);
        Path out = release.resolve("SHA256SUMS.sig");
        switch (sig) {
            case GOOD, GOOD_BUT_CHANGED_JAR -> tools.sign(keys.a, NAMESPACE, made.sums, out);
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

    @Test
    @DisplayName("REL-06 (D-0026) install-hook.sh from a release installs only a signed release, and from --jars verifies SHA256SUMS and its signature when they are there, and takes jars of your own as before")
    void rel06_installHookShDownloadAndLocalJars(@TempDir Path tmp) throws Exception {
        Tools tools = Tools.require();
        Keys keys = Keys.make(tools, tmp);
        Path script = copyWithKey("deploy/install-hook.sh", tmp.resolve("install-hook.sh"), keys.aPublic);

        // a signed release is installed under the version of the script
        Path release = tmp.resolve("release");
        prepare(tools, keys, release, Sig.GOOD);
        Path home = Files.createDirectories(tmp.resolve("home"));
        String ok = hookOutcome(tools, script, release, tmp, home, "--hosts=claude");
        assertThat(ok).startsWith("0 ").contains("verified");
        assertThat(requests(release)).startsWith("SHA256SUMS", "SHA256SUMS.sig", "ledger-client-hook.jar");
        assertThat(home.resolve("data/veridger-hook/" + rootVersion() + "/ledger-client-hook.jar")).isRegularFile();

        for (Sig bad : List.of(Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.OTHER_NAMESPACE, Sig.CHANGED_SUMS)) {
            Path fresh = tmp.resolve("release-" + bad);
            prepare(tools, keys, fresh, bad);
            Path freshHome = Files.createDirectories(tmp.resolve("home-" + bad));
            String out = hookOutcome(tools, script, fresh, tmp, freshHome, "--hosts=claude");
            assertThat(out).as(bad.toString()).startsWith("1 ");
            assertThat(out).as(bad.toString()).contains(bad == Sig.MISSING ? "failed to download SHA256SUMS.sig"
                    : "the signature of SHA256SUMS is not valid for the Veridger release key");
            assertThat(requests(fresh)).as(bad.toString()).doesNotContain("ledger-client-hook.jar");
            assertThat(freshHome.resolve("data")).as("nothing is installed: " + bad).doesNotExist();
        }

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
                Sig.GOOD_BUT_CHANGED_JAR)) {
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
                default -> assertThat(out).contains("the signature of SHA256SUMS is not valid for the Veridger release key");
            }
        }
        // a signature without SHA256SUMS
        Path lone = Files.createDirectories(tmp.resolve("lone"));
        Files.writeString(lone.resolve("ledger-client-hook.jar"), "mine");
        Files.writeString(lone.resolve("ledger-hook-resident.jar"), "mine");
        Files.writeString(lone.resolve("SHA256SUMS.sig"), "-----BEGIN SSH SIGNATURE-----\n-----END SSH SIGNATURE-----\n");
        assertThat(hookOutcome(tools, script, lone, tmp, Files.createDirectories(tmp.resolve("lone-home")), "--hosts=claude",
                "--jars=" + lone)).startsWith("1 ").contains("holds SHA256SUMS.sig but no SHA256SUMS");
    }

    private static String hookOutcome(Tools tools, Path script, Path release, Path tmp, Path home, String... options) throws Exception {
        Path java = fakeJava(tmp.resolve("java-" + release.getFileName() + "-" + home.getFileName()));
        List<String> args = new ArrayList<>();
        args.add(script.toString());
        args.add("--java=" + posix(java));
        args.addAll(List.of(options));
        return tools.runShell(tmp, Map.of("FAKE_RELEASE", posix(release), "HOME", home.toString(),
                "XDG_DATA_HOME", home.resolve("data").toString()), args.toArray(String[]::new));
    }

    // ---- the function of the Windows scripts ------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install.cmd", "deploy/install-hook.cmd", "deploy/veridger-updater.cmd" })
    @DisplayName("REL-07 Test-ReleaseSignature of each Windows script (Windows PowerShell with the OpenSSH client) accepts the signature of the pinned key and refuses no signature, a forged one, the key or namespace of another and a changed manifest")
    void rel07_powerShellFunctionMatrix(String script, @TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isWindows(), "needs Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.make(tools, tmp);
        Path sums = tmp.resolve("SHA256SUMS");
        Files.writeString(sums, "1111111111111111111111111111111111111111111111111111111111111111  ledger-cli.jar\n");
        Path good = tools.sign(keys.a, NAMESPACE, sums, tmp.resolve("good.sig"));
        Path otherKey = tools.sign(keys.b, NAMESPACE, sums, tmp.resolve("other-key.sig"));
        Path otherNamespace = tools.sign(keys.a, "other-namespace", sums, tmp.resolve("other-ns.sig"));
        Path forged = forge(good, tmp.resolve("forged.sig"));
        Path changed = Files.writeString(tmp.resolve("changed"), Files.readString(sums).replace('1', '2'));

        Matcher fn = Pattern.compile("(?ms)^function Test-ReleaseSignature.*?^}").matcher(Repository.read(script));
        assertThat(fn.find()).as(script).isTrue();
        Path harness = Files.writeString(tmp.resolve("harness.ps1"), "$releaseSigningKey = '" + keys.aPublic + "'\r\n" + fn.group()
                + "\r\ntry { Test-ReleaseSignature $args[0] $args[1]; Write-Output 'PASS'; exit 0 } "
                + "catch { Write-Output ('FAIL:' + $_.Exception.Message); exit 1 }\r\n");

        assertThat(powershell(harness, sums, good)).isEqualTo("0 PASS");
        assertThat(powershell(harness, sums, tmp.resolve("missing.sig"))).startsWith("1 FAIL:The release is not signed");
        for (Path bad : List.of(forged, otherKey, otherNamespace)) {
            assertThat(powershell(harness, sums, bad)).as(bad.getFileName().toString())
                    .startsWith("1 FAIL:The signature of SHA256SUMS is not valid for the Veridger release key");
        }
        assertThat(powershell(harness, changed, good)).startsWith("1 FAIL:The signature of SHA256SUMS is not valid");
        assertThat(Repository.read(script)).contains("OpenSSH").contains("Test-ReleaseSignature");
    }

    @Test
    @DisplayName("REL-08 (D-0026) install-hook.cmd from --jars verifies SHA256SUMS and its signature when they are there (run by cmd.exe), refuses a changed jar and a forged signature, and installs jars of your own as before")
    void rel08_installHookCmdLocalJars(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isWindows(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.make(tools, tmp);
        String text = Repository.read("deploy/install-hook.cmd");
        String replaced = text.replaceFirst("(?m)^\\$releaseSigningKey = '[^']*'",
                Matcher.quoteReplacement("$releaseSigningKey = '" + keys.aPublic + "'"));
        assertThat(replaced).isNotEqualTo(text);
        Path script = Files.writeString(tmp.resolve("install-hook.cmd"), replaced);
        Path fakeJava = Files.writeString(tmp.resolve("fake-java.cmd"), "@echo off\r\necho " + ATTESTATION + "\r\n",
                StandardCharsets.US_ASCII);

        for (Sig state : List.of(Sig.GOOD, Sig.MISSING, Sig.FORGED, Sig.OTHER_KEY, Sig.GOOD_BUT_CHANGED_JAR)) {
            Path dir = tmp.resolve("jars-" + state);
            prepare(tools, keys, dir, state);
            Path home = Files.createDirectories(tmp.resolve("home-" + state));
            Path local = Files.createDirectories(tmp.resolve("local-" + state));
            Path runner = Files.writeString(tmp.resolve("run-" + state + ".cmd"), "@echo off\r\nchcp 65001>nul\r\ncall \"" + script
                    + "\" --hosts=claude --jars=\"" + dir + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).redirectErrorStream(true);
            builder.environment().put("USERPROFILE", home.toString());
            builder.environment().put("LOCALAPPDATA", local.toString());
            // Windows PowerShell started from PowerShell 7 would take its module path
            builder.environment().remove("PSModulePath");
            Process process = builder.start();
            String out = process.inputReader(StandardCharsets.UTF_8).lines().collect(java.util.stream.Collectors.joining("\n"));
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
            if (state == Sig.GOOD) {
                assertThat(process.exitValue()).as(out).isZero();
                assertThat(local.resolve("Programs/veridger-hook/local/ledger-client-hook.jar")).isRegularFile();
                continue;
            }
            assertThat(process.exitValue()).as(state + ": " + out).isNotZero();
            assertThat(local.resolve("Programs")).as("nothing is installed: " + state).doesNotExist();
            assertThat(out).as(state.toString()).containsAnyOf("is not signed", "is not valid for the Veridger release key",
                    "SHA-256 mismatch for ledger-client-hook.jar");
        }
    }

    @Test
    @DisplayName("REL-09 (D-0026) install.cmd refuses a jars directory whose SHA256SUMS has no signature, or a signature of another key than the pinned one, before it starts anything (run by cmd.exe)")
    void rel09_installCmdRefusesUnsignedDirectory(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isWindows(), "needs cmd.exe, Windows PowerShell and the OpenSSH client of Windows");
        Tools tools = Tools.requireKeygen();
        Keys keys = Keys.make(tools, tmp);
        Path script = Path.of(System.getProperty("ledger.docs.root")).resolve("deploy/install.cmd");
        for (Sig state : List.of(Sig.MISSING, Sig.OTHER_KEY)) {
            Path dir = tmp.resolve("jars-" + state);
            prepare(tools, keys, dir, state);
            ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", script.toString(), dir.toString(), "winsw.exe",
                    "driver.jar", "org.postgresql.Driver", "owner", "app", "jdbc:postgresql://127.0.0.1/x").redirectErrorStream(true);
            builder.environment().remove("PSModulePath");
            Process process = builder.start();
            String out = process.inputReader(StandardCharsets.UTF_8).lines().collect(java.util.stream.Collectors.joining("\n"));
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
            assertThat(process.exitValue()).as(state + ": " + out).isNotZero();
            assertThat(out).as(state.toString()).containsAnyOf("is not signed", "is not valid for the Veridger release key");
            assertThat(out).as("nothing of the installer ran: " + state).doesNotContain("render-deploy", "install-default");
        }
    }

    private static boolean isWindows() {
        java.nio.file.FileSystem files = java.nio.file.FileSystems.getDefault();
        return files.supportedFileAttributeViews().contains("acl") && !files.supportedFileAttributeViews().contains("posix");
    }

    private static String powershell(Path harness, Path sums, Path sig) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                harness.toString(), sums.toString(), sig.toString()).redirectErrorStream(true);
        builder.environment().remove("PSModulePath");
        Process process = builder.start();
        String out = process.inputReader(StandardCharsets.UTF_8).lines().collect(java.util.stream.Collectors.joining("\n")).strip();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
        return process.exitValue() + " " + out;
    }

    // ---- the tools of the test --------------------------------------------------------------------------------------

    /** Two key pairs made by ssh-keygen in a directory of the test; the private keys stay there. */
    private record Keys(Path a, Path b, String aPublic) {

        static Keys make(Tools tools, Path dir) throws Exception {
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
            builder.environment().putAll(environment);
            Process process = builder.start();
            String out = process.inputReader(StandardCharsets.UTF_8).lines().collect(java.util.stream.Collectors.joining("\n")).strip();
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
            return process.exitValue() + " " + out;
        }
    }

    private static String onPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) {
            return null;
        }
        for (String directory : path.split(isWindows() ? ";" : ":")) {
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
