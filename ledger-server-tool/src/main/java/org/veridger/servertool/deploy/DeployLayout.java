// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.HostDefaults;
import org.veridger.commandline.UsageException;
import org.veridger.files.InstalledServices;
import org.veridger.files.ServiceRole;
import org.veridger.files.WindowsServiceAccount;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.secret.SecretFolder;

/**
 * Where an installation puts its files, and the names of it. An installation is an <em>instance</em> with a name (the default
 * comes from {@code InstallDefaults}): the product runs as two services, the MCP server (named {@code <name>}) and the admin web (named
 * {@code <name>-admin}), under <b>one</b> operating system service account that belongs to no person (on Linux the system user
 * {@code <name>}). Its purpose is to keep the secrets of the ledger (the admin token, the database password) away from the
 * accounts the agents run as, so the secret directory is readable by the service account only (on Linux: it is the service user's; on Windows the
 * installing user owns it and the service account reads it, and nobody else has access). Everything an instance owns
 * (the service names, the user, the jar directory, the settings and secret directory, the WinSW ids) follows the name, so two
 * instances can live on one host. The jar names are constants, and so is the rule that makes the name; a name is only accepted
 * through {@link DeployParameters}. The directories are created by {@code prepare-host} ({@link ServicePlatform}), which the command
 * {@code install} runs; {@code deploy/install.sh} and {@code deploy/install.cmd} only start that command.
 *
 * <p>Paths are written with {@code /} on both platforms (Java and Spring Boot accept it on Windows, and the text of a file is
 * the same wherever it is rendered).
 *
 * @param platform the operating system family the files are for
 * @param name     the name of the instance (already validated)
 * @param lib      the jars (on Windows also the WinSW executable and configuration of each service)
 * @param etc      the settings, the driver registration, the driver jars and the secret directory
 * @param data     what the installation keeps as data of its own, private to the service account: below it the attachment
 *                 directory ({@link #attachmentDirectory()}); Linux {@code /var/lib/<name>}, Windows {@code <home>/data}
 * @param logs     where the service wrapper writes its logs (Windows; null on Linux, where systemd keeps the journal)
 * @param serviceAccount the one account that both services run as and that every file of theirs is made for: on Linux a system
 *                 user and the group of that name, on Windows an account of {@link WindowsServiceAccount}
 */
public record DeployLayout(Platform platform,
        @Pattern(regexp = DeployForms.NAME, message = DeployOptions.NAME) String name, String lib, String etc, String data,
        @Nullable String logs, String serviceAccount) {

    /**
     * The layout for the default account of the platform: the name of the instance on Linux, {@link #WINDOWS_SERVICE_ACCOUNT}.
     */
    public DeployLayout(Platform platform, String name, String lib, String etc, String data, @Nullable String logs) {
        this(platform, name, lib, etc, data, logs, platform == Platform.WINDOWS ? WINDOWS_SERVICE_ACCOUNT : name);
    }

    /**
     * The operating system families an installation is rendered for; the one thing a render option decides, and only its name.
     * What each family does and what it accepts (its service definitions, the form of its paths, the host preparation) is its
     * {@code ServicePlatform}, found by this constant in one place.
     */
    public enum Platform {
        /** A Linux server: systemd units. */
        LINUX,
        /** A personal PC or a Windows server: WinSW services. */
        WINDOWS;

        /** The value of {@code --platform} that names it. */
        public String option() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The default service account on Windows: the predefined local account LocalService, which "has minimum privileges on the
     * local computer and presents anonymous credentials on the network"
     * (<a href="https://learn.microsoft.com/en-us/windows/win32/services/localservice-account">Microsoft Learn: LocalService Account</a>). It is no person's account, it needs no
     * password, and the installer can create nothing else without a PowerShell script or {@code net user} (see
     * {@code deploy/install.cmd}). It is shared by every instance of the host and by every other service that runs as it.
     *
     * <p>This is the name that the service control manager takes for the account in {@code sc.exe config obj=} (what
     * {@code CreateService} documents for {@code lpServiceStartName}: "If this parameter is NT AUTHORITY\LocalService,
     * CreateService uses the LocalService account", <a href="https://learn.microsoft.com/en-us/windows/win32/api/winsvc/nf-winsvc-createservicew">CreateServiceW</a>),
     * which is the same in every language of Windows; no SID form is documented there. It is an argument of the service manager and not
     * an account that the product looks up: the file system finds the account by its SID ({@link org.veridger.files.WellKnownAccount#SERVICE}).
     */
    public static final String WINDOWS_SERVICE_ACCOUNT = WindowsServiceAccount.LOCAL_SERVICE.accountName();
    /**
     * The account of a new Windows installation by the installer: a virtual account of its own for each service. This is the one
     * place that says so; an installation that is there keeps the account that it has.
     */
    public static final String NEW_INSTALLATION_WINDOWS_ACCOUNT = WindowsServiceAccount.VIRTUAL_SERVICE.accountName();
    public static final String MCP_JAR = "ledger-mcp-server.jar";
    public static final String ADMIN_JAR = "ledger-admin-web.jar";
    public static final String CLI_JAR = "ledger-cli.jar";
    public static final String SERVER_TOOL_JAR = "ledger-server-tool.jar";
    /** The host updater in the installation folder, which systemd starts. */
    public static final String UPDATER_SH = "veridger-updater.sh";
    /** The host updater in the installation folder, which the Windows task starts. */
    public static final String UPDATER_CMD = "veridger-updater.cmd";
    /** The name of the key folder of the attachments. */
    public static final String ATTACHMENT_KEYS = "attachment-keys";
    /** Where systemd reads the units of the administrator (Spring Boot, "Installing Spring Boot Applications"). */
    public static final String UNIT_DIRECTORY = "/etc/systemd/system";

    /**
     * The layout of a Linux instance: jars below {@code /opt/<name>}, the settings and the secrets below {@code /etc/<name>}, the
     * data below {@code /var/lib/<name>} (the place the Filesystem Hierarchy Standard gives to the variable data of a program).
     */
    public static DeployLayout linux(String name) {
        return new DeployLayout(Platform.LINUX, name, "/opt/" + name, HostDefaults.LINUX_SETTINGS_ROOT + "/" + name, "/var/lib/" + name, null);
    }

    /** The layout of a Windows instance in the home that the installer gives it, {@code C:/ProgramData/<name>}. */
    public static DeployLayout windows(String name) {
        return windows(name, HostDefaults.WINDOWS_HOME_ROOT + "/" + name);
    }

    /** The layout of a Windows instance below one directory (for example {@code C:/ProgramData/<name>}). */
    public static DeployLayout windows(String name, String home) {
        return new DeployLayout(Platform.WINDOWS, name, home + "/lib", home + HostDefaults.WINDOWS_SETTINGS, home + "/data", home + "/logs");
    }

    /**
     * The jar in {@code folder} that has the commands of the server: {@code ledger-server-tool.jar}, or {@code ledger-cli.jar} where
     * that one is absent. A release before 18.1.0 has no other, and the updater of 18.0.0 installs the three jars that it knows.
     */
    public static Path serverCommands(Path folder) {
        Path tool = folder.resolve(SERVER_TOOL_JAR);
        return Files.isRegularFile(tool, LinkOption.NOFOLLOW_LINKS) ? tool : folder.resolve(CLI_JAR);
    }

    /** Where the files of the attachments are kept: {@code <data>/attachments}, the setting {@code ledger.attachments.directory}. */
    public String attachmentDirectory() {
        return data + "/attachments";
    }

    /**
     * Where the key files of the attachments are kept: a folder of its own, Linux {@code /var/lib/<name>.attachment-keys}, Windows
     * {@code <home>/attachment-keys}, private to the service account like the secret directory (on Windows: the installing user
     * with everything and the service account with read; the setting {@code ledger.attachments.key-directory}). It is outside the
     * settings folder, so a copy of the settings never carries the keys, and outside the data folder, so a backup of the data
     * does not carry them beside the attachments. Spring Boot makes every file below a configuration tree a property, so it is
     * below none (see {@link #secretDirectory()}). The dot keeps the Linux name apart from the data folder of any instance,
     * whose name has none. Before 18.2.0 it was {@code <etc>/attachment-keys} ({@link AttachmentKeyRelocation} moves it).
     */
    public String attachmentKeyDirectory() {
        return platform == Platform.WINDOWS ? data.substring(0, data.lastIndexOf('/') + 1) + ATTACHMENT_KEYS
                : data + "." + ATTACHMENT_KEYS;
    }

    /**
     * Where the admin web writes {@code jdbc-driver.yaml}: {@code <etc>/driver-state}. Isolated from {@code <etc>} so
     * the service account never holds write permission on {@code application.yaml}, {@code local.yaml}, or service configs.
     */
    public String driverStateDirectory() {
        return etc + "/driver-state";
    }

    /**
     * Where the admin web stages self-update requests ({@code request.properties}, {@code staged/}): {@code <etc>/update}.
     * Isolated from {@code <etc>} so the service account can only write inside its dedicated update subdirectory.
     */
    public String updateDirectory() {
        return etc + "/update";
    }

    /** The secret directory, {@code <etc>/secrets}: it holds one folder per use ({@link #secretFolder}) and is itself no configuration tree. */
    public String secretDirectory() {
        return etc + "/secrets";
    }

    /** The folder of one use below the secret directory: the configuration tree that the processes which need it import. */
    public String secretFolder(SecretFolder folder) {
        return secretDirectory() + "/" + folder.directory();
    }

    /** The name of the MCP server service (systemd unit, WinSW service id). */
    public String mcpName() {
        return ServiceRole.MCP.serviceName(name);
    }

    /** The name of the admin web service. */
    public String adminName() {
        return ServiceRole.ADMIN.serviceName(name);
    }

    /**
     * This layout for the account of {@code --service-account}, or this one when none is given.
     *
     * @throws UsageException when the account cannot run the services: INVALID_DEPLOY_VALUE for a name that is no name of a
     *         system user (Linux), SERVICE_ACCOUNT_UNSUPPORTED for an account that is not in {@link WindowsServiceAccount}
     */
    public DeployLayout withServiceAccount(@Nullable String account) {
        if (account == null) {
            return this;
        }
        if (platform == Platform.WINDOWS) {
            return with(windowsServiceAccount(account).accountName());
        }
        if (!account.matches(DeployForms.SYSTEM_USER)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, DeployOptions.SERVICE_ACCOUNT);
        }
        return with(account);
    }

    private DeployLayout with(String account) {
        return new DeployLayout(platform, name, lib, etc, data, logs, account);
    }

    /** The services of a Windows installation and the accounts they run as. */
    public InstalledServices services() {
        return new InstalledServices(windowsServiceAccount(serviceAccount), name);
    }

    /** Whether this is a Windows installation whose services get an account of their own each. */
    public boolean usesVirtualAccounts() {
        return platform == Platform.WINDOWS && windowsServiceAccount(serviceAccount) == WindowsServiceAccount.VIRTUAL_SERVICE;
    }

    /** The account that the shared settings of a Windows installation below {@code etc} name; empty when there are none. */
    public static Optional<String> installedWindowsAccount(Path etc) throws IOException {
        Path shared = etc.resolve("application.yaml");
        if (!Files.isRegularFile(shared, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        List<String> lines = Files.readAllLines(shared, StandardCharsets.ISO_8859_1);
        // a file that the installer did not write says nothing about the account of the services
        return lines.stream().anyMatch(Text::isRendered)
                ? Optional.of(ServiceSettings.serviceAccountOf(lines))
                : Optional.empty();
    }

    /** The account that {@code name} names on Windows; see {@link #withServiceAccount} for the refusal. */
    static WindowsServiceAccount windowsServiceAccount(String name) {
        return WindowsServiceAccount.named(name).orElseThrow(() -> new UsageException(ServerErrorCode.SERVICE_ACCOUNT_UNSUPPORTED,
                Arrays.stream(WindowsServiceAccount.values()).map(WindowsServiceAccount::accountName)
                        .collect(Collectors.joining(", "))));
    }

    /** A name that ends with {@code -admin} would collide with the admin service of the instance without that ending. */
    @AssertTrue(message = DeployOptions.NAME)
    public boolean isNotAnAdminName() {
        return !name.endsWith("-admin");
    }
}
