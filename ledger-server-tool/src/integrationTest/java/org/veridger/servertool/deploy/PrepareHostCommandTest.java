// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.RecordingHostAccounts;

/**
 * INS-044: {@code prepare-host} does in Java what {@code install -d}, {@code install -m}, {@code mkdir}, {@code icacls} and
 * {@code copy} did in the installers: the directories with their owner and mode (Linux) or their ACLs (Windows), the copies of
 * the jars and the driver, the rendered files. Everything is put below a {@code --root}. Only an administrator can give a file to
 * another account. So the Linux tests play the service user with the account that runs the test (the names that are asked for
 * are checked), and the Windows test of the real ACLs runs only in an elevated prompt.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class PrepareHostCommandTest {

    private static final String[] COMMON = { "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app" };
    private static final String LINUX_JAVA = "--java=/usr/lib/jvm/java-25/bin/java";
    private static final String WINDOWS_JAVA = "--java=C:/Program Files/Java/jdk-25/bin/java.exe";

    @TempDir
    Path tmp;

    private Path jars() throws IOException {
        Path jars = tmp.resolve("jars");
        if (Files.exists(jars)) {
            return jars;
        }
        Files.createDirectories(jars);
        for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR, "driver.jar", "WinSW.exe")) {
            Files.writeString(jars.resolve(jar), "content of " + jar, StandardCharsets.UTF_8);
        }
        return jars;
    }

    private Outcome run(Cli cli, RecordingOutput output, String... more) throws IOException {
        List<String> args = new ArrayList<>(List.of("prepare-host", "--jars=" + jars(), "--driver-jar=" + jars().resolve("driver.jar"),
                "--root=" + tmp.resolve("root")));
        args.addAll(List.of(COMMON));
        args.addAll(List.of(more));
        // the Java of the platform of the instance, unless the test gave one
        if (args.stream().noneMatch(arg -> arg.startsWith("--java="))) {
            args.add(args.contains("--platform=windows") ? WINDOWS_JAVA : LINUX_JAVA);
        }
        return cli.run(tmp.resolve("secrets"), null, output, args.toArray(String[]::new));
    }

    private RecordingHostAccounts testUser() throws IOException {
        UserPrincipal user = Files.getOwner(tmp);
        GroupPrincipal group = Files.readAttributes(tmp, PosixFileAttributes.class).group();
        String name = DeployTestBeans.defaults().instanceName();
        return new RecordingHostAccounts(Map.of(name, user), Map.of(name, group));
    }

    private static String mode(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9180")
    @Test
    @RequiresPosixPermissions
    @DisplayName("INS-044 Linux: the directories get their mode (lib 0755, etc 0750, drivers 0755, secrets 0700) and the service user as owner where the service uses them; the jars and the driver are copied with 0644; the files are rendered; the service user and its group are looked up by the name of the instance")
    void ins044_prepareLinux(Cli cli) throws IOException {
        RecordingHostAccounts accounts = testUser();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withHostAccounts(accounts), output);

        assertThat(result.code()).isEmpty();
        Path root = tmp.resolve("root");
        assertThat(mode(root.resolve("opt/veridger"))).isEqualTo("rwxr-xr-x");
        assertThat(mode(root.resolve("etc/veridger"))).isEqualTo("rwxr-x---");
        assertThat(mode(root.resolve("etc/veridger/drivers"))).isEqualTo("rwxr-xr-x");
        assertThat(mode(root.resolve("etc/veridger/secrets"))).isEqualTo("rwx------");
        // SPL-005: one folder per use below the secrets, the service user's alone
        for (String folder : List.of("common", "admin", "mcp")) {
            assertThat(mode(root.resolve("etc/veridger/secrets/" + folder))).as(folder).isEqualTo("rwx------");
        }
        // ATA-036, SPL-004: the key folder outside the settings (in no configuration tree), the data folder and the attachment folder
        // below it: the service user's alone
        assertThat(mode(root.resolve("var/lib/veridger.attachment-keys"))).isEqualTo("rwx------");
        assertThat(mode(root.resolve("etc/veridger/driver-state"))).isEqualTo("rwx------");
        assertThat(mode(root.resolve("etc/veridger/update"))).isEqualTo("rwx------");
        assertThat(mode(root.resolve("var/lib/veridger"))).isEqualTo("rwx------");
        assertThat(mode(root.resolve("var/lib/veridger/attachments"))).isEqualTo("rwx------");
        UserPrincipal serviceUser = Files.getOwner(tmp);
        for (String folder : List.of("etc/veridger/secrets", "etc/veridger/secrets/common", "etc/veridger/secrets/admin",
                "etc/veridger/secrets/mcp", "var/lib/veridger.attachment-keys",
                "etc/veridger/driver-state", "etc/veridger/update",
                "var/lib/veridger", "var/lib/veridger/attachments")) {
            assertThat(Files.getOwner(root.resolve(folder))).as(folder).isEqualTo(serviceUser);
        }
        for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            Path copy = root.resolve("opt/veridger").resolve(jar);
            assertThat(Files.readString(copy)).as(jar).isEqualTo("content of " + jar);
            assertThat(mode(copy)).as(jar).isEqualTo("rw-r--r--");
        }
        assertThat(Files.readString(root.resolve("etc/veridger/drivers/driver.jar"))).isEqualTo("content of driver.jar");
        assertThat(Files.exists(root.resolve("etc/systemd/system/veridger.service"))).as("the files are rendered").isTrue();
        assertThat(accounts.askedUsers()).containsExactly("veridger");
        assertThat(accounts.askedGroups()).containsExactly("veridger");
        assertThat(output.info()).contains("Prepared the host for the instance veridger");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10447")
    @Test
    @RequiresPosixPermissions
    @DisplayName("Linux: a run over an installation that keeps its attachment keys in the settings folder moves them to the new key folder, which only the service user reaches, and names it in the settings")
    void aRunMovesTheAttachmentKeys(Cli cli) throws IOException {
        Path former = tmp.resolve("root/etc/veridger/attachment-keys");
        Files.createDirectories(former);
        Files.writeString(former.resolve("key-1"), "key-bytes");
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withHostAccounts(testUser()), output);

        assertThat(result.code()).isEmpty();
        Path moved = tmp.resolve("root/var/lib/veridger.attachment-keys");
        assertThat(moved.resolve("key-1")).hasContent("key-bytes");
        assertThat(former).doesNotExist();
        assertThat(mode(moved)).isEqualTo("rwx------");
        assertThat(Files.readString(tmp.resolve("root/etc/veridger/application.yaml")))
                .contains("key-directory: '/var/lib/veridger.attachment-keys'");
        assertThat(output.info()).contains("Moved the attachment keys from");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9181")
    @Test
    @RequiresPosixPermissions
    @DisplayName("INS-044 Linux: a re-run is an upgrade: a directory with the wrong mode gets the right one, a jar is replaced, a file that this command did not render is kept as <file>.backup")
    void ins044_aRerunRepairsAndReplaces(Cli cli) throws IOException {
        Path etc = tmp.resolve("root/etc/veridger");
        Files.createDirectories(etc);
        Files.setPosixFilePermissions(etc, PosixFilePermissions.fromString("rwxrwxrwx"));
        Path lib = tmp.resolve("root/opt/veridger");
        Files.createDirectories(lib);
        // ATA-036: a folder of the attachments that exists with the wrong mode gets the mode of a new one
        Path attachments = tmp.resolve("root/var/lib/veridger/attachments");
        Files.createDirectories(attachments);
        Files.setPosixFilePermissions(attachments, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(lib.resolve(DeployLayout.CLI_JAR), "an old jar");
        Path unit = tmp.resolve("root/etc/systemd/system/veridger.service");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT);

        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withHostAccounts(testUser()), output);

        assertThat(result.code()).isEmpty();
        // the first run says it moved the previous file
        assertThat(output.info()).contains("Kept the previous file of that name as").doesNotContain("already holds the same bytes");
        assertThat(mode(etc)).isEqualTo("rwxr-x---");
        assertThat(mode(attachments)).isEqualTo("rwx------");
        assertThat(Files.readString(lib.resolve(DeployLayout.CLI_JAR))).isEqualTo("content of ledger-cli.jar");
        assertThat(Files.readString(unit.resolveSibling("veridger.service.backup"))).isEqualTo(FOREIGN_UNIT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9182")
    @Test
    @RequiresPosixPermissions
    @DisplayName("Linux: a run that fails after it changed the mode of a directory puts the mode back as it found it, as the Windows platform does with the ACLs: the services that were stopped for the run can start again")
    void aFailedLinuxRunPutsTheModesBack(Cli cli) throws IOException {
        Path lib = tmp.resolve("root/opt/veridger");
        Files.createDirectories(lib);
        Files.setPosixFilePermissions(lib, PosixFilePermissions.fromString("rwx------"));
        Path etc = tmp.resolve("root/etc/veridger");
        Files.createDirectories(etc);
        Files.setPosixFilePermissions(etc, PosixFilePermissions.fromString("rwxrwxrwx"));
        // a file stands where the folder of the driver jars has to be: the run fails there, after the two folders above were changed
        Files.writeString(etc.resolve("drivers"), "not a folder");

        Outcome result = run(cli.withHostAccounts(testUser()), new RecordingOutput());

        assertThat(result.code()).contains(ServerErrorCode.HOST_FAILED);
        assertThat(mode(lib)).as("lib as it was").isEqualTo("rwx------");
        assertThat(mode(etc)).as("etc as it was").isEqualTo("rwxrwxrwx");
        assertThat(Files.getOwner(etc)).isEqualTo(Files.getOwner(tmp));
    }

    /** A unit that this command did not render (it has no marker of the renderer). */
    private static final String FOREIGN_UNIT = "[Unit]\nDescription=hand-written\n";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9183")
    @Test
    @RequiresPosixPermissions
    @DisplayName("Linux: after a rollback the foreign unit is in place again and its backup <unit>.backup is still there with the same bytes: prepare-host goes on, the backup is kept as it is and the rendered unit is written")
    void reh2Ins01_aBackupOfTheSameBytesIsKept(Cli cli) throws IOException {
        Path unit = tmp.resolve("root/etc/systemd/system/veridger.service");
        Path backup = unit.resolveSibling("veridger.service.backup");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT);
        Files.writeString(backup, FOREIGN_UNIT);
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli.withHostAccounts(testUser()), output);

        assertThat(result.failure()).isNull();
        assertThat(result.code()).isEmpty();
        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(backup)).isEqualTo(FOREIGN_UNIT);
        assertThat(Files.readString(unit)).contains("Rendered by `ledger-server-tool render-deploy`").doesNotContain("Description=hand-written");
        assertThat(output.info()).contains(backup.toString()).contains("Prepared the host for the instance veridger");
        // the backup was there already; the first-run sentence ("Kept the previous file") is not printed
        assertThat(output.info()).contains("already holds the same bytes").doesNotContain("Kept the previous file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9184")
    @Test
    @RequiresPosixPermissions
    @DisplayName("Linux: a foreign unit and a backup with other bytes: HOST_FAILED (exit 1) naming both files and no raw FileAlreadyExistsException; the unit and the backup are unchanged")
    void reh2Ins02_aBackupOfOtherBytesIsRefused(Cli cli) throws IOException {
        Path unit = tmp.resolve("root/etc/systemd/system/veridger.service");
        Path backup = unit.resolveSibling("veridger.service.backup");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT + "# changed since\n");
        Files.writeString(backup, FOREIGN_UNIT);

        Outcome result = run(cli.withHostAccounts(testUser()), new RecordingOutput());

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.HOST_FAILED);
        List<String> arguments = result.refusal().orElseThrow().arguments();
        assertThat(arguments.getFirst()).contains(unit.toString()).contains(backup.toString());
        assertThat(String.join(" ", arguments)).doesNotContain("FileAlreadyExistsException");
        assertThat(Files.readString(unit)).isEqualTo(FOREIGN_UNIT + "# changed since\n");
        assertThat(Files.readString(backup)).isEqualTo(FOREIGN_UNIT);
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("a bad name", new String[] { "--name=Bad_Name" }, ServerErrorCode.INVALID_DEPLOY_VALUE),
                Arguments.of("--winsw on Linux", new String[] { "--winsw=/x/WinSW.exe" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of("--regrant on Linux", new String[] { "--regrant" }, ServerErrorCode.INVALID_DEPLOY_VALUE),
                Arguments.of("a service user that does not exist", new String[] { "--name=no-such-user-x1" }, ServerErrorCode.HOST_FAILED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9185")
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("refusals")
    @RequiresPosixPermissions
    @DisplayName("INS-044 Linux: a refused option, or a service user the host does not have, changes nothing: no directory is created")
    void ins044_refusalsChangeNothing(String label, String[] more, ErrorKey code, Cli cli) throws IOException {
        Outcome result = run(cli.withHostAccounts(new RecordingHostAccounts(Map.of(), Map.of())), new RecordingOutput(), more);

        assertThat(result.code()).as(label).contains(code);
        assertThat(Files.exists(tmp.resolve("root"))).as(label).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9186")
    @Test
    @DisplayName("INS-044 a missing jar is HOST_FAILED naming the file, a missing option is a usage error: nothing is created")
    void ins044_missingInputs(Cli cli) throws IOException {
        Files.delete(jars().resolve(DeployLayout.ADMIN_JAR));
        Outcome missingJar = run(cli, new RecordingOutput());
        Outcome noJars = cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), "prepare-host", "--root=" + tmp.resolve("root"),
                "--driver-jar=" + tmp.resolve("jars/driver.jar"), COMMON[0], COMMON[1], LINUX_JAVA);
        Outcome noWinsw = cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), "prepare-host", "--root=" + tmp.resolve("root"),
                "--jars=" + tmp.resolve("jars"), "--driver-jar=" + tmp.resolve("jars/driver.jar"), "--platform=windows",
                "--home=C:/ProgramData/veridger", COMMON[0], COMMON[1], WINDOWS_JAVA);

        assertThat(missingJar.code()).contains(ServerErrorCode.HOST_FAILED);
        assertThat(missingJar.refusal().orElseThrow().arguments().getFirst()).endsWith(DeployLayout.ADMIN_JAR);
        assertThat(noJars.code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(noWinsw.code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(Files.exists(tmp.resolve("root"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9187")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("INS-044 a Linux instance on a file system without POSIX permissions is HOST_UNSUPPORTED (decided by the attribute views, not by the name of the system): nothing is created")
    void ins044_linuxNeedsPosix(Cli cli) throws IOException {
        Outcome result = run(cli, new RecordingOutput());

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.HOST_UNSUPPORTED);
        assertThat(Files.exists(tmp.resolve("root"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9188")
    @Test
    @RequiresPosixPermissions
    @DisplayName("INS-044 a Windows instance on a file system without ACLs is HOST_UNSUPPORTED: nothing is created")
    void ins044_windowsNeedsAcls(Cli cli) throws IOException {
        Outcome result = run(cli, new RecordingOutput(), "--platform=windows", "--home=C:/ProgramData/veridger",
                "--winsw=" + jars().resolve("WinSW.exe"), "--java=C:/Program Files/Java/jdk-25/bin/java.exe");

        assertThat(result.code()).contains(ServerErrorCode.HOST_UNSUPPORTED);
        assertThat(Files.exists(tmp.resolve("root"))).isFalse();
    }

    /** Whether this process may change what only an administrator may: it can list the configuration of the system. */
    private static boolean elevated() {
        try (DirectoryStream<Path> _ = Files.newDirectoryStream(Path.of("C:/Windows/System32/config"))) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9189")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("INS-044 (changed by PCS-034) Windows (in an elevated prompt): the home is closed to every account but SYSTEM and Administrators and takes nothing from the folders above, LocalService only lists it, its folders are closed and give the service account LocalService its access, the secret directory and the folder of the attachment keys are the installing user's with read for LocalService, the folders of the three uses in it also let SYSTEM read, the jars, the two WinSW executables and the driver are copied, the files are rendered")
    void ins044_prepareWindows(Cli cli) throws IOException, InterruptedException {
        assumeTrue(elevated(), "this needs an elevated prompt: only an administrator may close a folder to everybody else");
        FileSystem fileSystem = FileSystems.getDefault();
        Path home = tmp.resolve("root/C/ProgramData/veridger");
        Outcome result = run(cli, new RecordingOutput(), "--platform=windows", "--home=C:/ProgramData/veridger",
                "--winsw=" + jars().resolve("WinSW.exe"), "--java=C:/Program Files/Java/jdk-25/bin/java.exe");

        assertThat(result.code()).isEmpty();
        UserPrincipal system = ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.SYSTEM, WellKnownAccounts.host());
        UserPrincipal administrators = ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.ADMINISTRATORS, WellKnownAccounts.host());
        UserPrincipal service = ServicePrincipalAcl.principal(fileSystem);
        List<AclEntry> homeAcl = Files.getFileAttributeView(home, AclFileAttributeView.class).getAcl();
        assertThat(homeAcl.stream().map(AclEntry::principal)).as(home.toString())
                .containsExactlyInAnyOrder(system, administrators, service);
        assertThat(homeAcl).as(home.toString()).filteredOn(entry -> entry.principal().equals(service)).singleElement()
                .satisfies(entry -> {
                    assertThat(entry.permissions()).isEqualTo(ServicePrincipalAcl.READ_FOLDER);
                    assertThat(entry.flags()).isEmpty();
                });
        for (Path folder : List.of(home.resolve("lib"), home.resolve("etc"), home.resolve("etc/drivers"),
                home.resolve("etc/driver-state"), home.resolve("etc/update"), home.resolve("logs"),
                home.resolve("data"), home.resolve("data/attachments"))) {
            List<AclEntry> acl = Files.getFileAttributeView(folder, AclFileAttributeView.class).getAcl();
            assertThat(acl.stream().map(AclEntry::principal)).as(folder.toString()).containsExactlyInAnyOrder(system, administrators, service);
        }
        UserPrincipal installer = ProcessAccount.principal(fileSystem);
        for (Path folder : List.of(home.resolve("etc/secrets"), home.resolve("attachment-keys"))) {
            List<AclEntry> acl = Files.getFileAttributeView(folder, AclFileAttributeView.class).getAcl();
            assertThat(acl.stream().map(AclEntry::principal)).as(folder.toString()).containsExactlyInAnyOrder(installer, service);
        }
        // the host updater, which runs as SYSTEM, reads what the services import
        for (Path folder : List.of(home.resolve("etc/secrets/common"), home.resolve("etc/secrets/admin"),
                home.resolve("etc/secrets/mcp"))) {
            List<AclEntry> acl = Files.getFileAttributeView(folder, AclFileAttributeView.class).getAcl();
            assertThat(acl.stream().map(AclEntry::principal)).as(folder.toString())
                    .containsExactlyInAnyOrder(installer, service, system);
            assertThat(acl).as(folder.toString()).filteredOn(entry -> entry.principal().equals(system)).singleElement()
                    .satisfies(entry -> assertThat(entry.permissions()).isEqualTo(ServicePrincipalAcl.READ_FOLDER));
        }
        assertThat(Files.readString(home.resolve("lib/veridger.exe"))).isEqualTo("content of WinSW.exe");
        assertThat(Files.readString(home.resolve("lib/veridger-admin.exe"))).isEqualTo("content of WinSW.exe");
        assertThat(Files.readString(home.resolve("lib").resolve(DeployLayout.CLI_JAR))).isEqualTo("content of ledger-cli.jar");
        assertThat(Files.readString(home.resolve("etc/drivers/driver.jar"))).isEqualTo("content of driver.jar");
        assertThat(Files.exists(home.resolve("lib/veridger.xml"))).isTrue();

        // opened to one more account by hand, the home still takes nothing from the folders above
        String icacls = Path.of(System.getenv("SystemRoot"), "System32", "icacls.exe").toString();
        assertThat(new ProcessBuilder(icacls, home.toString(), "/grant", "*S-1-5-32-546:(RX)")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectErrorStream(true).start().waitFor()).isZero();
        UserPrincipal guests = fileSystem.getUserPrincipalLookupService().lookupPrincipalByName("BUILTIN\\Guests");
        assertThat(Files.getFileAttributeView(home, AclFileAttributeView.class).getAcl().stream().map(AclEntry::principal))
                .containsExactlyInAnyOrder(system, administrators, service, guests);
    }
}
