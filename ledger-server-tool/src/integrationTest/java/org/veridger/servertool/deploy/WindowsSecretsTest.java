// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.ScriptedSecretInput;

/**
 * PCS-035, PCS-036 (and WSEC-12, changed): {@code prepare-host} on a real file system with ACLs (Windows), run twice, with a secret
 * of the installing user in between, and a re-run that fails. The service account LocalService must read what the installing user
 * made (PCS-031: the effective rights are computed by the Windows API from the ACL; running as LocalService is not done). Closing the
 * home to everybody but SYSTEM and Administrators needs an elevated prompt, so these cases are skipped (an assumption, not a failure)
 * in a prompt that is not elevated and run on the Windows test server. The order of the steps is {@link WindowsPlatformTest}, which
 * runs everywhere. There is nothing to take back: the secrets are never handed to the service account.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class WindowsSecretsTest {

    private static final String HOME_OPTION = "--home=C:/ProgramData/veridger";
    private static final String JAVA = "--java=C:/Program Files/Java/jdk-25/bin/java.exe";
    private static final String ADMIN_TOKEN_NAME = "ledger.admin.token";
    private static final String ADMIN_TOKEN_VALUE = "never-printed-0123456789";

    @TempDir
    Path tmp;

    /** Whether this process may change what only an administrator may: it can list the configuration of the system. */
    private static boolean elevated() {
        try (DirectoryStream<Path> _ = Files.newDirectoryStream(Path.of("C:/Windows/System32/config"))) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private Path home() {
        return tmp.resolve("root/C/ProgramData/veridger");
    }

    private Path jars() throws IOException {
        Path jars = tmp.resolve("jars");
        if (!Files.exists(jars)) {
            Files.createDirectories(jars);
            for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR, "driver.jar", "WinSW.exe")) {
                Files.writeString(jars.resolve(jar), "content of " + jar, StandardCharsets.UTF_8);
            }
        }
        return jars;
    }

    private Outcome prepareHost(Cli cli, String... more) throws IOException {
        List<String> arguments = new ArrayList<>(List.of("prepare-host", "--jars=" + jars(),
                "--driver-jar=" + jars().resolve("driver.jar"), "--root=" + tmp.resolve("root"),
                "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app", "--platform=windows",
                HOME_OPTION, "--winsw=" + jars().resolve("WinSW.exe"), JAVA));
        arguments.addAll(List.of(more));
        return cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), arguments.toArray(String[]::new));
    }

    /** Stores a secret through the command, the real {@code SecretStore} path (the ACL it creates, the temporary file and the move). */
    private void storeAdminToken(Cli cli) {
        Outcome stored = cli.run(home().resolve("etc/secrets"), new ScriptedSecretInput(ADMIN_TOKEN_VALUE.toCharArray()),
                new RecordingOutput(), "secret-set", ADMIN_TOKEN_NAME);
        assertThat(stored.code()).as("secret-set of %s", ADMIN_TOKEN_NAME).isEmpty();
    }

    private static List<AclEntry> acl(Path path) throws IOException {
        return Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).getAcl();
    }

    private static Set<AclEntryPermission> allowedPermissions(Path path, UserPrincipal principal) throws IOException {
        return acl(path).stream()
                .filter(entry -> entry.type() == AclEntryType.ALLOW && entry.principal().equals(principal))
                .flatMap(entry -> entry.permissions().stream())
                .collect(Collectors.toSet());
    }

    private static List<List<AclEntry>> acls(List<Path> paths) throws IOException {
        List<List<AclEntry>> all = new ArrayList<>();
        for (Path path : paths) {
            all.add(acl(path));
        }
        return all;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9216")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("PCS-036 prepare-host, a secret of the installing user, prepare-host again: both runs succeed, the secret and its folders are unchanged, and the service account LocalService has the effective right to read the secret, the secrets folder, the settings folder and the jars, to write only driver-state and update (not etc), and nothing on the secrets but read; Everyone has no right on the secrets")
    void pcs036_aRerunAndTheServiceAccountReads(Cli cli) throws IOException {
        assumeTrue(elevated(), "this needs an elevated prompt: only an administrator may close the home to everybody else");
        assertThat(prepareHost(cli).code()).as("the first run").isEmpty();
        Path secrets = home().resolve("etc/secrets");
        Path keys = home().resolve("attachment-keys");
        Path folder = secrets.resolve("admin");
        Path secret = folder.resolve("ledger.admin.token");
        storeAdminToken(cli);
        List<Path> paths = List.of(home(), home().resolve("lib"), home().resolve("etc"), secrets, keys, secret, folder);
        List<List<AclEntry>> before = acls(paths);

        Outcome rerun = prepareHost(cli);

        assertThat(rerun.code()).as("the re-run").isEmpty();
        assertThat(Files.readString(secret)).isEqualTo(ADMIN_TOKEN_VALUE);
        assertThat(acl(secrets)).as("the secrets folder is not changed by a re-run").isEqualTo(before.get(3));
        assertThat(acl(keys)).isEqualTo(before.get(4));
        assertThat(acl(secret)).isEqualTo(before.get(5));
        assertThat(acl(folder)).as("the folder of the use is not changed by a re-run").isEqualTo(before.get(6));
        assertThat(acl(secret)).as("the service account, the installing user and the host updater only").hasSize(3);
        UserPrincipal service = ServicePrincipalAcl.principal(FileSystems.getDefault());
        UserPrincipal everyone = ServicePrincipalAcl.principal(
                FileSystems.getDefault(), WellKnownAccount.EVERYONE, WellKnownAccounts.host());
        for (Path path : List.of(secrets, folder, keys, secret)) {
            Set<AclEntryPermission> servicePerms = allowedPermissions(path, service);
            assertThat(servicePerms).as("read of %s", path).contains(AclEntryPermission.READ_DATA);
            assertThat(servicePerms).as("no change of %s", path).doesNotContain(
                    AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE,
                    AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER);
            assertThat(allowedPermissions(path, everyone)).as("Everyone on %s", path).isEmpty();
        }
        Path jar = home().resolve("lib").resolve(DeployLayout.MCP_JAR);
        assertThat(allowedPermissions(jar, service)).as("the service account reads the jar")
                .contains(AclEntryPermission.READ_DATA).doesNotContain(AclEntryPermission.WRITE_DATA);
        assertThat(allowedPermissions(home().resolve("etc"), service))
                .as("the service account reads etc without writing it")
                .contains(AclEntryPermission.READ_DATA).doesNotContain(AclEntryPermission.WRITE_DATA);
        for (String writable : List.of("etc/driver-state", "etc/update")) {
            assertThat(allowedPermissions(home().resolve(writable), service))
                    .as("the service account writes %s", writable).contains(AclEntryPermission.WRITE_DATA);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10698")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("prepare-host --regrant gives a secret that was put back without the service account to it again")
    void aRestoredSecretIsGivenToTheServiceAccountAgain(Cli cli) throws IOException {
        assumeTrue(elevated(), "this needs an elevated prompt: only an administrator may close the home to everybody else");
        assertThat(prepareHost(cli).code()).isEmpty();
        storeAdminToken(cli);
        Path secret = home().resolve("etc/secrets/admin").resolve(ADMIN_TOKEN_NAME);
        UserPrincipal service = ServicePrincipalAcl.principal(FileSystems.getDefault());
        // as a restore leaves a file: nothing in it names the service account
        Files.getFileAttributeView(secret, AclFileAttributeView.class)
                .setAcl(acl(secret).stream().filter(entry -> !entry.principal().equals(service)).toList());

        Outcome regrant = prepareHost(cli, "--regrant");

        assertThat(regrant.code()).isEmpty();
        assertThat(allowedPermissions(secret, service)).contains(AclEntryPermission.READ_DATA)
                .doesNotContain(AclEntryPermission.WRITE_DATA);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10088")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a secret that the installing user stores can be read, and not changed, by the service account that the "
            + "installation was rendered for")
    void theGivenServiceAccountReadsAStoredSecret(Cli cli) throws IOException {
        cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), "render-deploy", "--root=" + tmp.resolve("root"),
                "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app", "--platform=windows",
                HOME_OPTION, JAVA, "--service-account=LocalSystem");
        Files.createDirectories(home().resolve("etc"));

        storeAdminToken(cli.withArguments("--ledger.secrets.home=" + home().resolve("etc")));

        UserPrincipal service = ServicePrincipalAcl.principal(FileSystems.getDefault(), WellKnownAccount.SYSTEM,
                WellKnownAccounts.host());
        assertThat(allowedPermissions(home().resolve("etc/secrets/admin").resolve(ADMIN_TOKEN_NAME), service))
                .contains(AclEntryPermission.READ_DATA)
                .doesNotContain(AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE, AclEntryPermission.WRITE_ACL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9217")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("WSEC-12 (changed by PCS-035) a re-run that fails after the folders were changed (a jar cannot be replaced: its path is a folder) leaves the ACL of the home and of its folders as it was, so the stopped services can start again, and does not touch the secrets")
    void wsec12_aFailedRerunLeavesTheAclAsItWas(Cli cli) throws IOException {
        assumeTrue(elevated(), "this needs an elevated prompt: only an administrator may close the home to everybody else");
        assertThat(prepareHost(cli).code()).isEmpty();
        Path secrets = home().resolve("etc/secrets");
        Path secret = secrets.resolve("admin").resolve("ledger.admin.token");
        storeAdminToken(cli);
        Path lib = home().resolve("lib");
        Path jar = lib.resolve(DeployLayout.CLI_JAR);
        Files.delete(jar);
        Files.createDirectories(jar.resolve("blocker"));
        List<Path> paths = List.of(home(), lib, home().resolve("etc"), home().resolve("etc/drivers"), home().resolve("logs"),
                home().resolve("data"), home().resolve("data/attachments"), secrets, secret);
        List<List<AclEntry>> before = acls(paths);

        Outcome rerun = prepareHost(cli);

        assertThat(rerun.code()).contains(ServerErrorCode.HOST_FAILED);
        assertThat(acls(paths)).as("the ACL of every path").isEqualTo(before);
    }
}
