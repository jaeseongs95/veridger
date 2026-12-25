// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.DeployLayout.Platform;

/**
 * DPL-02 to DPL-09: what differs between the operating system families is in the platform adapters ({@link ServicePlatform})
 * and nowhere else. An adapter holds the syntax of a path as its platform writes it into its files (a Linux path, a drive
 * path), the form of the path of the Java runtime, and the steps that only some platforms have. The code that is common to the
 * platforms holds none of it.
 */
@VeridgerKind("INT")
class PlatformBoundaryTest {

    private static final Path MAIN = Path.of("src", "main", "java", "org", "veridger", "servertool");
    private static final String LINUX_JAVA = "/usr/lib/jvm/java-25/bin/java";
    private static final String WINDOWS_JAVA = "C:/Program Files/Java/jdk-25/bin/java.exe";

    private final ServicePlatforms platforms = DeployTestBeans.platforms();
    private final ServicePlatform onLinux = platforms.of(Platform.LINUX);
    private final ServicePlatform onWindows = platforms.of(Platform.WINDOWS);
    private final DeployLayout linux = DeployLayout.linux("x");
    private final DeployLayout windows = DeployLayout.windows("x", "C:/ProgramData/x");

    private static DeployParameters parameters(DeployLayout layout, String java) {
        return new DeployParameters(layout, java, "jdbc:postgresql://db.example.org:5432/ledger", "ledger_app", "ledger", 8765,
                8865, null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9171")
    @Test
    @DisplayName("DPL-02 a path as a platform writes it into its files is put below a root by that platform: a Linux path drops its leading slash, a Windows path makes its drive letter a directory name")
    void dpl02_aPathBelowARoot() {
        Path root = Path.of("root");

        assertThat(onLinux.hostPath(root, "/etc/x/mcp.yaml")).isEqualTo(root.resolve("etc/x/mcp.yaml"));
        assertThat(onWindows.hostPath(root, "C:/ProgramData/x/lib")).isEqualTo(root.resolve("C/ProgramData/x/lib"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9172")
    @ParameterizedTest
    @EnumSource(Platform.class)
    @DisplayName("DPL-02 without a root a path that is not an absolute path of this host is refused naming platform, whichever platform wrote it (the file system of the host decides)")
    void dpl02_aPathWithoutARootIsAPathOfTheHost(Platform platform) {
        assertThatThrownBy(() -> platforms.of(platform).hostPath(null, "relative/x"))
                .isInstanceOfSatisfying(UsageException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);
                    assertThat(refused.arguments()).containsExactly(DeployOptions.PLATFORM);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9173")
    @Test
    @DisplayName("DPL-03 the code common to the platforms (the writer of files, the forms of the values) holds no drive letter pattern and no path form of an operating system: the paths are Path and the file system of the host")
    void dpl03_theCommonCodeHoldsNoPathForm() throws IOException {
        for (String file : new String[] { "deploy/DeployFiles.java" }) {
            // the class of the letters of a drive, [A-Za-z], closed right after the z
            assertThat(Files.readString(MAIN.resolve(file))).as(file).doesNotContain("WINDOWS_PATH").doesNotContain("A-Za-z]");
        }
        assertThat(Files.readString(MAIN.resolve("deploy/DeployForms.java"))).doesNotContain("WINDOWS_PATH")
                .doesNotContain("WINDOWS_JAVA").doesNotContain("POSIX_PATH").doesNotContain("A-Za-z]:");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9174")
    @Test
    @DisplayName("DPL-04 each platform judges the form of the path of the Java runtime: Linux refuses a drive path and a space, Windows accepts a drive path with a space (Program Files) and refuses a Linux path")
    void dpl04_theFormOfTheJavaPath() {
        assertThat(onLinux.refusedOptions(parameters(linux, LINUX_JAVA))).isEmpty();
        assertThat(onLinux.refusedOptions(parameters(linux, WINDOWS_JAVA))).containsExactly(DeployOptions.JAVA);
        assertThat(onLinux.refusedOptions(parameters(linux, "/usr/lib/jvm/java 25/bin/java")))
                .containsExactly(DeployOptions.JAVA);
        assertThat(onWindows.refusedOptions(parameters(windows, WINDOWS_JAVA))).isEmpty();
        assertThat(onWindows.refusedOptions(parameters(windows, LINUX_JAVA))).containsExactly(DeployOptions.JAVA);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9175")
    @Test
    @DisplayName("DPL-05 what only some platforms do is a capability that only they implement: the service wrapper is Windows's (PCS: no seal); every platform is a ServicePlatform")
    void dpl05_theCapabilities() {
        assertThat(platforms.capability(Platform.WINDOWS, ServiceWrappers.class)).isPresent();
        assertThat(platforms.capability(Platform.LINUX, ServiceWrappers.class)).isEmpty();
        for (Platform platform : Platform.values()) {
            assertThat(platforms.capability(platform, ServicePlatform.class)).isPresent();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9176")
    @Test
    @DisplayName("DPL-06 the value record, the layout and the platform enum hold no flag of a platform: the record does not ask which platform it is for and the enum is a name")
    void dpl06_noFlagOfAPlatformInTheCommonTypes() throws IOException {
        assertThat(Files.readString(MAIN.resolve("deploy/DeployParameters.java"))).doesNotContain("platform()");
        assertThat(Files.readString(MAIN.resolve("deploy/DeployLayout.java"))).doesNotContain("javaPathForm");
        assertThat(Platform.values()).extracting(Platform::option).containsExactly("linux", "windows");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9177")
    @Test
    @DisplayName("DPL-07 (changed by PCS-037) the installer takes no privilege and changes no owner: no class of privileges, no native call in the module (the one boundary is in ledger-files), WindowsAccess is a component with no collaborator, and the sources of the module name none of them")
    void dpl07_noPrivilegesAndNoChangeOfOwner() throws IOException {
        assertThat(WindowsAccess.class).hasAnnotation(Component.class);
        assertThat(WindowsAccess.class.getDeclaredConstructors()).allSatisfy(constructor -> assertThat(constructor.getParameterCount()).isZero());
        new ApplicationContextRunner().withUserConfiguration(WindowsAccess.class)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(WindowsAccess.class));
        try (Stream<Path> sources = Files.walk(MAIN)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(source, StandardCharsets.UTF_8)).as(source.toString()).doesNotContain("SeTakeOwnershipPrivilege")
                        .doesNotContain("SeRestorePrivilege").doesNotContain("AdjustTokenPrivileges").doesNotContain("java.lang.foreign")
                        .doesNotContain("PrivilegeNotHeld").doesNotContain("reassign").doesNotContain("HostSealing")
                        .doesNotContain("SealHostCommand");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9178")
    @Test
    @DisplayName("DPL-09 the options of the JVM are written in one place (JvmPreset) for what Java renders, and once in each installer, which starts Java before the preset can speak; the installers' option is the preset's, and every Java command of an installer uses the variable")
    void dpl09_theJvmOptionsAreAPreset() throws IOException {
        try (Stream<Path> sources = Files.walk(MAIN)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (!"JvmPreset.java".equals(source.getFileName().toString())) {
                    assertThat(Files.readString(source, StandardCharsets.UTF_8)).as(source.toString()).doesNotContain("-Duser.timezone");
                }
            }
        }
        assertThat(JvmPreset.OPTIONS).isEqualTo("-Duser.timezone=UTC");
        assertThat(JvmPreset.SERVICE_OPTIONS).isEqualTo("-Duser.timezone=UTC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1");
        assertThat(JvmPreset.serviceJar("/opt/x/y.jar"))
                .isEqualTo("-Duser.timezone=UTC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1 -jar /opt/x/y.jar");
        assertThat(Service.mcp(linux).arguments(linux))
                .startsWith(JvmPreset.serviceJar(linux.lib() + "/" + DeployLayout.MCP_JAR) + " ");

        Path root = Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"),
                "ledger.docs.root is set by the test task of the module"));
        String shell = Files.readString(root.resolve("deploy/install.sh"), StandardCharsets.UTF_8);
        String cmd = Files.readString(root.resolve("deploy/install.cmd"), StandardCharsets.UTF_8);
        assertThat(shell.split("-Duser\\.timezone", -1)).as("install.sh writes the option once").hasSize(2);
        assertThat(cmd.split("-Duser\\.timezone", -1)).as("install.cmd writes the option once").hasSize(2);
        assertThat(shell).contains("\nJVM_OPTS=" + JvmPreset.OPTIONS + "\n");
        assertThat(cmd).contains("set \"JVMOPTS=" + JvmPreset.OPTIONS + "\"");
        assertThat(shell.lines().filter(line -> line.contains(" -jar ") && line.contains("\"$JAVA\"") && !line.startsWith("echo "))
                .toList()).isNotEmpty().allSatisfy(line -> assertThat(line).contains("\"$JAVA\" $JVM_OPTS -jar "));
        assertThat(cmd.lines().filter(line -> line.contains(" -jar ") && !line.strip().toLowerCase(Locale.ROOT).startsWith("rem "))
                .toList()).isNotEmpty().allSatisfy(line -> assertThat(line).contains("%JVMOPTS% -jar "));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9179")
    @Test
    @DisplayName("DPL-08 (changed by) the executable jars of the programs that reach a Windows native boundary (the command line tool, the server tool, the MCP server, the admin web, the light hook client and the resident hook program) carry the manifest attribute Enable-Native-Access: ALL-UNNAMED, and no installer gives --enable-native-access on a command line")
    void dpl08_theJarsThatCallTheOperatingSystemAllowItInTheirManifest() throws IOException {
        Path root = Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"),
                "ledger.docs.root is set by the test task of the module"));

        for (String module : new String[] { "ledger-cli", "ledger-server-tool", "ledger-mcp-server", "ledger-admin-web",
                "ledger-hook-client", "ledger-client-resident" }) {
            assertThat(Files.readString(root.resolve(module + "/build.gradle.kts"), StandardCharsets.UTF_8)).as(module)
                    .contains("\"Enable-Native-Access\" to \"ALL-UNNAMED\"");
        }
        for (String script : new String[] { "deploy/install.cmd", "deploy/install.sh" }) {
            assertThat(Files.readString(root.resolve(script), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT)).as(script)
                    .doesNotContain("--enable-native-access").doesNotContain("%native%");
        }
    }
}
