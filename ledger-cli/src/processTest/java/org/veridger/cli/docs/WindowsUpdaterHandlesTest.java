// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.HostShells;

/**
 * The Windows host updater ({@code deploy/veridger-updater.cmd}) runs as SYSTEM, and the service account can
 * modify the {@code update} folder in {@code etc} and everything below it. The updater used to look at a path and then use the
 * path, so the service could put a directory junction where the staged folder had been between the two steps. It now holds
 * the folder {@code update} and its {@code staged} folder open without {@code FILE_SHARE_DELETE} and works on their files only
 * through handles that it has checked.
 *
 * <p>25 read the script. 37 run the helper part of the script (the lines between its two marker
 * comments) with Windows PowerShell in a temporary folder: no administrator, no service, no scheduled task and no ProgramData are
 * needed. The junctions are made with {@code mklink /J}, which needs no privilege. A test of that kind is skipped where the file
 * system has no ACL attribute view or has a POSIX one (the capability decides, never the name of the operating system, ARC-033).
 * Nothing waits on a clock: the one test that holds the folders open reads the line that the helper prints when it holds them.
 */
class WindowsUpdaterHandlesTest {

    private static final String UPDATER = "deploy/veridger-updater.cmd";
    private static final String PS_MARKER = "#__VERIDGER_UPDATER_PS__";
    private static final String BEGIN = "# --- begin pinned file helpers";
    private static final String END = "# --- end pinned file helpers";
    private static final String HERE_BEGIN = "$pinSource = @'";
    private static final String HERE_END = "\n'@";

    /** A variable that names a folder or file that the service can write. */
    private static final Pattern SERVICE_VARIABLE = Pattern.compile("\\$(?:upd|staged|reqFile|statusFile|tmpSt)\\b");
    /** A cmdlet or call that reads, writes, copies, moves or deletes through the path it is given. */
    private static final Pattern PATH_OPERATION = Pattern.compile(
            "\\b(?:Copy-Item|Move-Item|Remove-Item|Rename-Item|Set-Content|Add-Content|Out-File|New-Item|Get-Content|Get-Item|Set-Acl)\\b"
                    + "|\\[(?:System\\.)?IO\\.(?:File|Directory)]");

    // ---- the script ---------------------------------------------------------------------------------------------------

    private static String script() {
        return Repository.read(UPDATER).replace("\r\n", "\n");
    }

    private static String powerShell() {
        String text = script();
        int marker = text.indexOf(PS_MARKER);
        assertThat(marker).as("the updater has its PowerShell marker").isPositive();
        return text.substring(marker + PS_MARKER.length());
    }

    private static String helperRegion() {
        String text = script();
        int begin = text.indexOf(BEGIN);
        int end = text.indexOf(END);
        assertThat(begin).as("the updater has the line %s", BEGIN).isNotNegative();
        assertThat(end).as("the updater has the line %s", END).isGreaterThan(begin);
        return text.substring(begin, end + END.length());
    }

    private static String csharp() {
        String region = helperRegion();
        int begin = region.indexOf(HERE_BEGIN);
        int end = region.indexOf(HERE_END, begin);
        assertThat(begin).isNotNegative();
        assertThat(end).isGreaterThan(begin);
        return region.substring(begin + HERE_BEGIN.length(), end);
    }

    /** The PowerShell of the updater without the C# text of the helper and without the comment lines. */
    private static String code() {
        String ps = powerShell();
        int begin = ps.indexOf(HERE_BEGIN);
        int end = ps.indexOf(HERE_END, begin);
        String outside = begin < 0 ? ps : ps.substring(0, begin) + ps.substring(end + HERE_END.length());
        StringBuilder out = new StringBuilder();
        for (String line : outside.lines().toList()) {
            if (!line.strip().startsWith("#")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    @Test
    @DisplayName("the updater changes nothing in the update folder of the service or its staged folder through a path, and removes a file of the lib folder only through the old helper")
    void noPathOperationInTheServiceFolders() {
        List<String> offending = new ArrayList<>();
        for (String line : code().lines().toList()) {
            if (SERVICE_VARIABLE.matcher(line).find() && PATH_OPERATION.matcher(line).find()) {
                offending.add(line.strip());
            }
        }
        assertThat(offending).as("lines that use a path of the update or staged folder with a path operation").isEmpty();

        Matcher calls = Pattern.compile("Remove-SafeFile (\\S+)").matcher(code());
        List<String> arguments = new ArrayList<>();
        while (calls.find()) {
            arguments.add(calls.group(1));
        }
        assertThat(arguments).as("Remove-SafeFile is for the recovery marker in lib only").isNotEmpty().containsOnly("$recovery");

        String text = code();
        assertThat(text).contains("Open-PinnedFolder $upd", "Open-PinnedFolder $staged",
                "Copy-PinnedFile $updPin 'request.properties'", "Copy-PinnedFile $stagedPin $j",
                "Remove-PinnedFile $stagedPin $f", "Remove-PinnedFile $updPin 'request.properties'");
        assertThat(helperRegion()).contains("$updPin.WriteNewChild($tmpName, $content)",
                "$updPin.ReplaceChild($tmpName, 'status.properties')");
    }

    @Test
    @DisplayName("the signature check and the compiler of the helper write only into the closed work folder: no GetTempFileName, TMP and TEMP point to $work before anything is compiled")
    void temporaryFilesAreInTheWorkFolder() {
        String text = code();
        assertThat(powerShell()).doesNotContain("GetTempFileName").doesNotContain("[System.IO.Path]::GetTemp");
        Matcher signature = Pattern.compile("(?ms)^function Test-ReleaseSignature.*?^}").matcher(text);
        assertThat(signature.find()).isTrue();
        assertThat(signature.group()).contains("Join-Path $work 'allowed-signers'", "Join-Path $work 'ssh-keygen.out'",
                "Join-Path $work 'ssh-keygen.err'");
        String helper = helperRegion();
        assertThat(helper).contains("$env:TMP = $tempDir", "$env:TEMP = $tempDir");
        assertThat(helper.indexOf("$env:TMP = $tempDir")).isLessThan(helper.indexOf("Add-Type -TypeDefinition $pinSource"));

        // the work folder is created and closed before the helper is compiled, and the helper before the first held folder
        assertThat(text).containsSubsequence("Set-Acl -Path $work -AclObject $acl", "Initialize-PinnedHelper $work",
                "$updPin = Open-PinnedFolder $upd", "Copy-PinnedFile $updPin 'request.properties'");
        // the only other Add-Type loads an assembly of the framework and writes nothing
        List<String> addTypes = new ArrayList<>();
        for (String line : code().lines().toList()) {
            if (line.contains("Add-Type")) {
                addTypes.add(line.strip());
            }
        }
        assertThat(addTypes).containsExactly("Add-Type -AssemblyName System.IO.Compression.FileSystem",
                "Add-Type -TypeDefinition $pinSource -Language CSharp");
    }

    @Test
    @DisplayName("with no request file the updater ends before it compiles anything or holds a folder, and a failure before the held update folder touches nothing in it")
    void theMinuteTickStaysLight() {
        String ps = powerShell();
        int early = ps.indexOf("if (-not (Test-Path -LiteralPath $reqFile -PathType Leaf)) { exit 0 }");
        assertThat(early).isPositive();
        assertThat(early).isLessThan(ps.indexOf(BEGIN));
        assertThat(early).isLessThan(ps.indexOf("Initialize-PinnedHelper $work"));
        // the first Add-Type of the script is the assembly of the framework; the compile comes after the early end
        assertThat(ps.indexOf("Add-Type -TypeDefinition")).isGreaterThan(early);

        String helper = helperRegion();
        assertThat(helper).contains("function Remove-RequestFile {\n  if ($null -ne $updPin)")
                .contains("function Write-Status($st, $ver, $detail) {\n  if ($null -eq $updPin) { return }");
        // the lines of the failure path say why nothing was written when the folder could not be held
        assertThat(ps).contains("if ($null -eq $updPin) { [Console]::Error.WriteLine('Veridger host updater: '");
        // the held folders are released at the end of the run
        assertThat(ps).containsSubsequence("} finally {", "$stagedPin.Dispose()", "$updPin.Dispose()", "$lock.Dispose()");
    }

    @Test
    @DisplayName("the script keeps to Windows PowerShell 5.1 and the helper to the C# 5 that its compiler knows")
    void syntaxOfFiveOne() {
        String text = code();
        for (String modern : List.of("&&", "||", " ?? ", "?.", "-Parallel", "$IsWindows", "ForEach-Object -Parallel")) {
            assertThat(text).as("PowerShell 7 only: %s", modern).doesNotContain(modern);
        }
        String source = csharp();
        for (String modern : List.of("=>", "?.", "nameof(", "$\"", "out var", " is var ", "?[", "using static", " when (")) {
            assertThat(source).as("C# newer than 5: %s", modern).doesNotContain(modern);
        }
        assertThat(source).contains("public sealed class VeridgerPinnedFolder : IDisposable");
    }

    @Test
    @DisplayName("the helper declares the Win32 functions as the documentation does, holds the folders without FILE_SHARE_DELETE, never follows a link and checks every file before it reads or deletes it")
    void win32DeclarationsAndChecks() {
        String source = csharp();
        // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-createfilew
        assertThat(source).contains("SafeFileHandle CreateFileW(string fileName, uint desiredAccess, uint shareMode, IntPtr securityAttributes, "
                + "uint creationDisposition, uint flagsAndAttributes, IntPtr templateFile);");
        // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getfileinformationbyhandle
        assertThat(source).contains("bool GetFileInformationByHandle(SafeFileHandle file, out ByHandleFileInformation information);");
        assertThat(source).containsSubsequence("public uint FileAttributes;", "public FileTime CreationTime;", "public FileTime LastAccessTime;",
                "public FileTime LastWriteTime;", "public uint VolumeSerialNumber;", "public uint FileSizeHigh;", "public uint FileSizeLow;",
                "public uint NumberOfLinks;", "public uint FileIndexHigh;", "public uint FileIndexLow;");
        // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getfinalpathnamebyhandlew
        assertThat(source).contains("uint GetFinalPathNameByHandleW(SafeFileHandle file, StringBuilder path, uint length, uint flags);");
        // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-setfileinformationbyhandle and FILE_DISPOSITION_INFO
        assertThat(source).contains("bool SetFileInformationByHandle(SafeFileHandle file, int informationClass, "
                + "ref FileDispositionInformation information, uint size);", "private const int FileDispositionInfoClass = 4;",
                "public byte DeleteFile;");
        // https://learn.microsoft.com/en-us/windows/win32/api/winbase/nf-winbase-movefileexw
        assertThat(source).contains("bool MoveFileExW(string existingName, string newName, uint flags);", "private const uint ReplaceExisting = 1;");

        // the held folder: read access (a handle with attribute access alone sets no share restriction), shared for read and write
        // and never for delete, a reparse point is opened as itself and refused
        assertThat(source).contains("CreateFileW(expectedPath, GenericRead, ShareRead | ShareWrite, IntPtr.Zero, DispositionOpenExisting, "
                + "FlagBackupSemantics | FlagOpenReparsePoint, IntPtr.Zero)");
        assertThat(source).doesNotContain("ShareDelete").doesNotContain("FILE_SHARE_DELETE");
        assertThat(source.split("ShareAny", -1).length - 1).as("ShareAny: its declaration and the attribute-only look").isEqualTo(2);
        assertThat(source).contains("throw new IOException(\"Refused reparse point: \" + expectedPath);",
                "if (!SamePath(finalPath, expectedPath))");
        // a child: no link followed, a regular file with one link directly in the held folder, deleted through its handle
        assertThat(source).contains("CreateFileW(full, access, share, IntPtr.Zero, DispositionOpenExisting, FlagBackupSemantics | FlagOpenReparsePoint, IntPtr.Zero)",
                "(information.FileAttributes & (AttributeDirectory | AttributeReparsePoint)) == 0", "information.NumberOfLinks == 1",
                "SamePath(FinalPath(file), full)");
        assertThat(source).contains("OpenRegular(name, DeleteAccess | ReadAttributesAccess, ShareRead, out size, out state)",
                "SetFileInformationByHandle(file, FileDispositionInfoClass, ref disposition");
        assertThat(source).contains("OpenRegular(name, GenericRead, ShareRead, out size, out state)", "if (size > maxBytes)", "if (total > maxBytes)");
        // a new file never replaces or follows a link of its name
        assertThat(source).contains("CreateFileW(full, GenericWrite, 0, IntPtr.Zero, DispositionCreateNew, FlagOpenReparsePoint, IntPtr.Zero)");
    }

    @Test
    @DisplayName("the script header and both installation guides say that the updater holds the update folders open and works on their files only through checked handles")
    void documented() {
        String header = script().lines().takeWhile(line -> !line.startsWith("setlocal")).toList().toString();
        assertThat(header).contains("FILE_SHARE_DELETE", "checked", "junction");
        String english = Repository.read("docs/installation.md");
        assertThat(english).contains("`FILE_SHARE_DELETE`", "junction", "`etc\\update\\staged`", "SYSTEM");
        String korean = Repository.read("docs/installation.ko.md");
        assertThat(korean).contains("`FILE_SHARE_DELETE`", "정션", "`etc\\update\\staged`", "SYSTEM");
    }

    // ---- the helper, run by Windows PowerShell -----------------------------------------------------------------------

    private static final String HARNESS = """
            $root = $args[0]
            $work = Join-Path $root 'work'
            function Say($key, $value) { Write-Output ($key + '=' + $value) }
            function Run-Case($key, $body) { try { Say $key (& $body) } catch { Say $key ('EXC:' + $_.Exception.Message) } }
            function P($names) { $r = $root; foreach ($n in $names) { $r = Join-Path $r $n }; return $r }
            Initialize-PinnedHelper $work
            Run-Case 'a.junction' { $x = Open-PinnedFolder (P @('a', 'upd', 'staged')); $x.Dispose(); 'OPENED' }
            Run-Case 'a.parent' { $x = Open-PinnedFolder (P @('a', 'upd')); $x.Dispose(); 'OPENED' }
            Run-Case 'a.missing' { $x = Open-PinnedFolder (P @('a', 'upd', 'nothing')); $x.Dispose(); 'OPENED' }
            Run-Case 'a.file' { $x = Open-PinnedFolder (P @('a', 'upd', 'plain.txt')); $x.Dispose(); 'OPENED' }
            $c = Open-PinnedFolder (P @('c', 'upd', 'staged'))
            Run-Case 'c.delete' { Remove-PinnedFile $c 'ledger-cli.jar' }
            Run-Case 'c.again' { Remove-PinnedFile $c 'ledger-cli.jar' }
            Run-Case 'c.dots' { Remove-PinnedFile $c '..' }
            Run-Case 'c.path' { Remove-PinnedFile $c 'sub/other.jar' }
            $c.Dispose()
            $d = Open-PinnedFolder (P @('d', 'upd', 'staged'))
            Run-Case 'd.junction' { Remove-PinnedFile $d 'dirlink' }
            Run-Case 'd.folder' { Remove-PinnedFile $d 'realdir' }
            $d.Dispose()
            $e = Open-PinnedFolder (P @('e', 'upd', 'staged'))
            Run-Case 'e.hardlink' { Remove-PinnedFile $e 'linked.jar' }
            $e.Dispose()
            $f = Open-PinnedFolder (P @('f', 'upd', 'staged'))
            Run-Case 'f.over' { Copy-PinnedFile $f 'big.jar' (Join-Path $work 'f-over.jar') 999 }
            Run-Case 'f.exact' { Copy-PinnedFile $f 'big.jar' (Join-Path $work 'f-exact.jar') 1000 }
            Run-Case 'f.junction' { Copy-PinnedFile $f 'dirlink' (Join-Path $work 'f-dirlink.jar') 1000 }
            Run-Case 'f.hardlink' { Copy-PinnedFile $f 'linked.jar' (Join-Path $work 'f-linked.jar') 1000 }
            Run-Case 'f.missing' { Copy-PinnedFile $f 'nothing.jar' (Join-Path $work 'f-missing.jar') 1000 }
            Run-Case 'f.existing' { Copy-PinnedFile $f 'big.jar' (Join-Path $work 'f-exact.jar') 1000 }
            $f.Dispose()
            $updPin = Open-PinnedFolder (P @('s1', 'upd'))
            Run-Case 's1.write' { Write-Status 'SUCCEEDED' '12.0.0' ('line one' + [char]10 + 'path C:' + [char]92 + 'x'); 'WRITTEN' }
            $updPin.Dispose()
            $updPin = Open-PinnedFolder (P @('s2', 'upd'))
            Run-Case 's2.write' { Write-Status 'FAILED' '12.0.0' 'x'; 'RETURNED' }
            $updPin.Dispose()
            $updPin = Open-PinnedFolder (P @('s3', 'upd'))
            Run-Case 's3.first' { $updPin.WriteNewChild('t.tmp', [byte[]](65, 66)); 'CREATED' }
            Run-Case 's3.second' { $updPin.WriteNewChild('t.tmp', [byte[]](67)); 'CREATED' }
            Run-Case 's3.junction' { $updPin.WriteNewChild('link.tmp', [byte[]](68)); 'CREATED' }
            Run-Case 's3.inspect' { $updPin.InspectChild('link.tmp') + ' ' + $updPin.InspectChild('t.tmp') + ' ' + $updPin.InspectChild('nothing') + ' ' + $updPin.InspectChild('dir') }
            $updPin.Dispose()
            $updHeld = Open-PinnedFolder (P @('b', 'upd'))
            $stagedHeld = Open-PinnedFolder (P @('b', 'upd', 'staged'))
            Write-Output 'PINNED'
            $null = [Console]::In.ReadLine()
            $stagedHeld.Dispose()
            $updHeld.Dispose()
            Write-Output 'RELEASED'
            """;

    /** The start of what a step that the held folders refuse answers. */
    private static final String REFUSED = "REFUSED";

    private record Cases(Map<String, String> said, Map<String, String> facts) {
    }

    private static final class CasesRun {
        private static final Cases RESULT = run();

        private static Cases run() {
            try {
                Fixture fixture = new Fixture();
                try {
                    return runIn(fixture);
                } finally {
                    fixture.close();
                }
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException("the helper run failed: " + e, e);
            }
        }
    }

    private static Cases runIn(Fixture fixture) throws IOException, InterruptedException {
        Path root = fixture.root;
        Files.createDirectories(root.resolve("work"));

        Path aOutside = fixture.dir("a", "outside");
        Files.writeString(aOutside.resolve("victim.jar"), "victim");
        Files.writeString(aOutside.resolve("SHA256SUMS"), "sums");
        fixture.dir("a", "upd");
        Files.writeString(fixture.at("a", "upd", "plain.txt"), "plain");
        fixture.junction(fixture.at("a", "upd", "staged"), aOutside);

        Path cStaged = fixture.dir("c", "upd", "staged");
        Files.writeString(cStaged.resolve("ledger-cli.jar"), "jar-c");
        Files.writeString(cStaged.resolve("keep.jar"), "keep-c");

        Path dOutside = fixture.dir("d", "outside");
        Files.writeString(dOutside.resolve("keep.jar"), "keep-d");
        Path dStaged = fixture.dir("d", "upd", "staged");
        fixture.junction(dStaged.resolve("dirlink"), dOutside);
        Files.createDirectories(dStaged.resolve("realdir"));
        Files.writeString(dStaged.resolve("realdir").resolve("inner.jar"), "inner");

        Path eStaged = fixture.dir("e", "upd", "staged");
        Path eOther = fixture.dir("e", "other");
        Files.writeString(eStaged.resolve("linked.jar"), "linked");
        Files.createLink(eOther.resolve("same.jar"), eStaged.resolve("linked.jar"));

        Path fStaged = fixture.dir("f", "upd", "staged");
        byte[] big = new byte[1000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 251);
        }
        Files.write(fStaged.resolve("big.jar"), big);
        Files.writeString(fStaged.resolve("linked.jar"), "linked");
        Files.createLink(fixture.dir("f", "other").resolve("same.jar"), fStaged.resolve("linked.jar"));
        Path fOutside = fixture.dir("f", "outside");
        Files.writeString(fOutside.resolve("target.jar"), "target");
        fixture.junction(fStaged.resolve("dirlink"), fOutside);

        Path s1 = fixture.dir("s1", "upd");
        Files.writeString(s1.resolve("status.properties"), "old");
        Path s2Outside = fixture.dir("s2", "outside");
        Path s2 = fixture.dir("s2", "upd");
        fixture.junction(s2.resolve("status.properties"), s2Outside);
        Path s3Outside = fixture.dir("s3", "outside");
        Path s3 = fixture.dir("s3", "upd");
        fixture.junction(s3.resolve("link.tmp"), s3Outside);
        Files.createDirectories(s3.resolve("dir"));
        Path bUpd = fixture.dir("b", "upd");
        Path bStaged = fixture.dir("b", "upd", "staged");

        Path harness = Files.writeString(root.resolve("harness.ps1"),
                "$ErrorActionPreference = 'Stop'\r\n" + helperRegion().replace("\n", "\r\n") + "\r\n" + HARNESS.replace("\n", "\r\n"));
        // the cases run first; then the helper holds the folders of b until the test has tried what a service can do in them
        List<String> output = new ArrayList<>();
        Map<String, String> held = new LinkedHashMap<>();
        ProcessBuilder builder = new ProcessBuilder(powershellCommand(harness, root.toString())).redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        Process process = builder.start();
        try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
            String line = reader.readLine();
            while (line != null && !"PINNED".equals(line)) {
                output.add(line);
                line = reader.readLine();
            }
            held.put("b.pinned", String.valueOf(line));
            if (line != null) {
                tryWhileHeld(root, bUpd, bStaged, held);
                process.getOutputStream().write('\n');
                process.getOutputStream().flush();
                String last = reader.readLine();
                while (last != null && !"RELEASED".equals(last)) {
                    output.add(last);
                    last = reader.readLine();
                }
                held.put("b.released", String.valueOf(last));
                for (String rest = reader.readLine(); rest != null; rest = reader.readLine()) {
                    output.add(rest);
                }
            }
            assertThat(process.waitFor(180, TimeUnit.SECONDS)).as(String.join("\n", output)).isTrue();
            assertThat(process.exitValue()).as(String.join("\n", output)).isZero();
        } finally {
            process.destroyForcibly();
        }
        held.put("b.renamedAfter", attempt(() -> String.valueOf(Files.isDirectory(
                Files.move(bStaged, root.resolve("b").resolve("staged-renamed"))))));
        held.put("transcript", String.join("\n", output));

        Map<String, String> said = new LinkedHashMap<>();
        for (String line : output) {
            int equals = line.indexOf('=');
            if (equals > 0) {
                said.put(line.substring(0, equals), line.substring(equals + 1));
            }
        }
        assertThat(said).as("the output of the helper run:\n%s", String.join("\n", output)).containsKey("s3.inspect");

        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("a.victim", Files.readString(aOutside.resolve("victim.jar")));
        facts.put("a.sums", Files.readString(aOutside.resolve("SHA256SUMS")));
        facts.put("c.gone", String.valueOf(Files.notExists(cStaged.resolve("ledger-cli.jar"))));
        facts.put("c.kept", String.valueOf(Files.exists(cStaged.resolve("keep.jar"))));
        facts.put("d.junction", String.valueOf(Files.exists(dStaged.resolve("dirlink"), LinkOption.NOFOLLOW_LINKS)));
        facts.put("d.outside", Files.readString(dOutside.resolve("keep.jar")));
        facts.put("d.inner", String.valueOf(Files.exists(dStaged.resolve("realdir").resolve("inner.jar"))));
        facts.put("e.first", Files.readString(eStaged.resolve("linked.jar")));
        facts.put("e.second", Files.readString(eOther.resolve("same.jar")));
        facts.put("f.exact", String.valueOf(java.util.Arrays.equals(big, Files.readAllBytes(root.resolve("work").resolve("f-exact.jar")))));
        for (String none : List.of("f-over.jar", "f-dirlink.jar", "f-linked.jar", "f-missing.jar")) {
            facts.put(none, String.valueOf(Files.exists(root.resolve("work").resolve(none))));
        }
        facts.put("f.outside", Files.readString(fOutside.resolve("target.jar")));
        facts.put("s1.status", String.join("\n", Files.readAllLines(s1.resolve("status.properties"))));
        facts.put("s1.names", String.join(",", names(s1)));
        facts.put("s2.outside", String.join(",", names(s2Outside)));
        facts.put("s2.names", String.join(",", names(s2)));
        facts.put("s3.tmp", Files.readString(s3.resolve("t.tmp")));
        facts.put("s3.outside", String.join(",", names(s3Outside)));
        facts.put("s3.names", String.join(",", names(s3)));
        facts.putAll(held);
        return new Cases(said, facts);
    }

    /**
     * What a service that wants to put a junction in place of the staged folder has to do first (rename or delete a held folder),
     * and what FileUpdateQueue does in the held folders (create, atomic rename over, delete, list), tried while the helper holds them.
     */
    private static void tryWhileHeld(Path root, Path upd, Path staged, Map<String, String> held) {
        held.put("b.stagedRename", attempt(() -> Files.move(staged, root.resolve("b").resolve("staged-renamed")).toString()));
        held.put("b.stagedDelete", attempt(() -> {
            Files.delete(staged);
            return "DELETED";
        }));
        held.put("b.updRename", attempt(() -> Files.move(upd, root.resolve("b").resolve("upd-renamed")).toString()));
        held.put("b.stagedFolder", String.valueOf(Files.isDirectory(staged, LinkOption.NOFOLLOW_LINKS)));
        held.put("b.updFolder", String.valueOf(Files.isDirectory(upd, LinkOption.NOFOLLOW_LINKS)));
        held.put("b.queue", attempt(() -> {
            Path tmp = staged.resolve("ledger-cli.jar.tmp");
            Files.writeString(tmp, "one");
            Files.move(tmp, staged.resolve("ledger-cli.jar"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            Files.writeString(tmp, "two");
            Files.move(tmp, staged.resolve("ledger-cli.jar"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            String content = Files.readString(staged.resolve("ledger-cli.jar"));
            Path request = upd.resolve("request.properties.tmp");
            Files.writeString(request, "targetVersion=12.0.0");
            Files.move(request, upd.resolve("request.properties"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            Files.createDirectories(upd);
            Files.createDirectories(staged);
            String listed = String.join(",", names(staged));
            Files.delete(staged.resolve("ledger-cli.jar"));
            Files.delete(upd.resolve("request.properties"));
            return content + "|" + listed;
        }));
    }

    /** A step on the file system that may be refused. */
    private interface Step {
        String run() throws IOException;
    }

    /** What the step answered, or {@link #REFUSED} and the reason when the file system refused it with an IOException. */
    private static String attempt(Step step) {
        try {
            return step.run();
        } catch (IOException refused) {
            return REFUSED + ": " + refused;
        }
    }

    private static List<String> names(Path directory) throws IOException {
        try (Stream<Path> children = Files.list(directory)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    @DisplayName("a staged folder that is a junction to another folder is refused when it is held, a missing folder and a file are refused too, and the files of the folder the junction points to stay")
    void aJunctionInPlaceOfTheStagedFolderIsRefused() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("a.junction")).startsWith("EXC:Refused reparse point: ").endsWith("staged");
        assertThat(run.said().get("a.parent")).isEqualTo("OPENED");
        assertThat(run.said().get("a.missing")).startsWith("EXC:Cannot open the folder ");
        assertThat(run.said().get("a.file")).startsWith("EXC:");
        assertThat(run.facts().get("a.victim")).isEqualTo("victim");
        assertThat(run.facts().get("a.sums")).isEqualTo("sums");
    }

    @Test
    @DisplayName("while the update folder and the staged folder are held they cannot be renamed or deleted (so no junction can take their place), the service can still create, rename and delete files in them, and they are free again when the helper lets go")
    void heldFoldersCannotBeRenamedOrDeleted() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Map<String, String> facts = CasesRun.RESULT.facts();
        String transcript = facts.get("transcript");

        assertThat(facts.get("b.pinned")).as("the helper held both folders:\n%s", transcript).isEqualTo("PINNED");
        // what a service that wants to put a junction in place of the staged folder has to do first
        assertThat(facts.get("b.stagedRename")).as("rename of the held staged folder").startsWith(REFUSED);
        assertThat(facts.get("b.stagedDelete")).as("delete of the held staged folder").startsWith(REFUSED);
        assertThat(facts.get("b.updRename")).as("rename of the held update folder").startsWith(REFUSED);
        assertThat(facts.get("b.stagedFolder")).isEqualTo("true");
        assertThat(facts.get("b.updFolder")).isEqualTo("true");
        // what FileUpdateQueue does in them: create, atomic rename over (the content is the second write), delete, list
        assertThat(facts.get("b.queue")).isEqualTo("two|ledger-cli.jar");
        assertThat(facts.get("b.released")).as("the helper let go:\n%s", transcript).isEqualTo("RELEASED");
        assertThat(facts.get("b.renamedAfter")).as("the staged folder is free again and can be renamed").isEqualTo("true");
    }

    @Test
    @DisplayName("a regular file of the held folder is deleted through its handle, a file that is already gone and a name with a path in it are not")
    void aRegularFileIsDeleted() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("c.delete")).isEqualTo("DELETED");
        assertThat(run.facts().get("c.gone")).isEqualTo("true");
        assertThat(run.facts().get("c.kept")).isEqualTo("true");
        assertThat(run.said().get("c.again")).isEqualTo("MISSING");
        assertThat(run.said().get("c.dots")).startsWith("ERROR:Invalid file name");
        assertThat(run.said().get("c.path")).startsWith("ERROR:Invalid file name");
    }

    @Test
    @DisplayName("a child that is a directory junction or a folder is not deleted, the junction stays and the files it points to and the files in the folder stay")
    void aJunctionOrFolderChildIsNotDeleted() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("d.junction")).isEqualTo("NOT_REGULAR");
        assertThat(run.said().get("d.folder")).isEqualTo("NOT_REGULAR");
        assertThat(run.facts().get("d.junction")).isEqualTo("true");
        assertThat(run.facts().get("d.outside")).isEqualTo("keep-d");
        assertThat(run.facts().get("d.inner")).isEqualTo("true");
    }

    @Test
    @DisplayName("a file with a second hard link is not deleted, and both names keep their content")
    void aFileWithAnotherLinkIsNotDeleted() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("e.hardlink")).isEqualTo("NOT_REGULAR");
        assertThat(run.facts().get("e.first")).isEqualTo("linked");
        assertThat(run.facts().get("e.second")).isEqualTo("linked");
    }

    @Test
    @DisplayName("a copy above the size limit fails and writes nothing, a copy at the limit is byte for byte the file, a junction, a hard link and a missing file are refused, and an existing destination is never overwritten")
    void aCopyKeepsTheLimitAndTheChecks() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("f.over")).isEqualTo("TOO_LARGE");
        assertThat(run.facts().get("f-over.jar")).isEqualTo("false");
        assertThat(run.said().get("f.exact")).isEqualTo("OK");
        assertThat(run.facts().get("f.exact")).isEqualTo("true");
        assertThat(run.said().get("f.junction")).isEqualTo("NOT_REGULAR");
        assertThat(run.facts().get("f-dirlink.jar")).isEqualTo("false");
        assertThat(run.said().get("f.hardlink")).isEqualTo("NOT_REGULAR");
        assertThat(run.facts().get("f-linked.jar")).isEqualTo("false");
        assertThat(run.said().get("f.missing")).isEqualTo("MISSING");
        assertThat(run.facts().get("f-missing.jar")).isEqualTo("false");
        assertThat(run.said().get("f.existing")).startsWith("EXC:");
        assertThat(run.facts().get("f.exact")).isEqualTo("true");
        assertThat(run.facts().get("f.outside")).isEqualTo("target");
    }

    @Test
    @DisplayName("the status is a new file renamed over status.properties: the old status is replaced by the four lines (a line end and a backslash of the detail are escaped) and no temporary file is left")
    void theStatusIsWrittenAsANewFile() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("s1.write")).isEqualTo("WRITTEN");
        List<String> lines = List.of(run.facts().get("s1.status").split("\n", -1));
        assertThat(lines).hasSize(4);
        assertThat(lines.get(0)).isEqualTo("state=SUCCEEDED");
        assertThat(lines.get(1)).isEqualTo("targetVersion=12.0.0");
        assertThat(lines.get(2)).matches("updatedAt=\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
        assertThat(lines.get(3)).isEqualTo("detail=line one path C:\\\\x");
        assertThat(run.facts().get("s1.names")).isEqualTo("status.properties");
    }

    @Test
    @DisplayName("a status.properties that is a junction is left alone and nothing is written through it, and a new file never takes the place of an existing name, a junction of that name included")
    void aStatusThatIsALinkAndANewFileThatExists() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Cases run = CasesRun.RESULT;

        assertThat(run.said().get("s2.write")).isEqualTo("RETURNED");
        assertThat(run.facts().get("s2.outside")).isEmpty();
        assertThat(run.facts().get("s2.names")).isEqualTo("status.properties");

        assertThat(run.said().get("s3.first")).isEqualTo("CREATED");
        assertThat(run.facts().get("s3.tmp")).isEqualTo("AB");
        assertThat(run.said().get("s3.second")).startsWith("EXC:");
        assertThat(run.said().get("s3.junction")).startsWith("EXC:");
        assertThat(run.facts().get("s3.outside")).isEmpty();
        assertThat(run.facts().get("s3.names")).isEqualTo("dir,link.tmp,t.tmp");
        assertThat(run.said().get("s3.inspect")).isEqualTo("REPARSE FILE MISSING FOLDER");
    }

    // ---- the tools of the test ---------------------------------------------------------------------------------------

    private static List<String> powershellCommand(Path harness, String... arguments) {
        List<String> command = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                harness.toString()));
        command.addAll(List.of(arguments));
        return command;
    }

    /** A temporary folder of the test; its junctions are removed as links before the tree is deleted, so that no target is walked. */
    private static final class Fixture {
        private final Path root;
        private final List<Path> junctions = new ArrayList<>();

        Fixture() throws IOException {
            this.root = Files.createTempDirectory("i0135-").toRealPath();
        }

        Path at(String... names) {
            Path path = root;
            for (String name : names) {
                path = path.resolve(name);
            }
            return path;
        }

        Path dir(String... names) throws IOException {
            return Files.createDirectories(at(names));
        }

        void junction(Path link, Path target) throws IOException {
            DirectoryLinks.createDirectoryLink(link, target);
            junctions.add(link);
        }

        void close() throws IOException {
            for (Path junction : junctions) {
                Files.deleteIfExists(junction);
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
