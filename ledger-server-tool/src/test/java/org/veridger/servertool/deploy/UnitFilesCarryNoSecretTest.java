// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ARC-035 (the unit files): no file that {@code render-deploy} makes (the systemd units of a Linux server, the service definitions
 * of a Windows PC and server) carries a secret on a command line or in an environment assignment: a secret reaches a program
 * through the secret store, which the units import as a config tree of files, never through an argument. The installer scripts are
 * scanned by INS-022 and INS-034.
 */
@VeridgerKind("UNIT")
class UnitFilesCarryNoSecretTest {

    private static final Pattern OPTION = Pattern.compile("--([A-Za-z][A-Za-z0-9.-]*)(?:=|\\s|$)");
    private static final Pattern ENVIRONMENT = Pattern.compile("^\\s*Environment(File)?\\s*=(.*)$");

    private static Map<String, String> linuxServer() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.JAVA, "/usr/lib/jvm/java-25/bin/java");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://db.example.org:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        return values;
    }

    private static Map<String, String> windowsPc() {
        Map<String, String> values = new HashMap<>();
        values.put(DeployOptions.PLATFORM, "windows");
        values.put(DeployOptions.HOME, "C:/ProgramData/veridger");
        values.put(DeployOptions.JAVA, "C:/Program Files/Java/jdk-25/bin/java.exe");
        values.put(DeployOptions.JDBC_URL, "jdbc:postgresql://localhost:5432/ledger");
        values.put(DeployOptions.APP_ACCOUNT, "ledger_app");
        return values;
    }

    private static boolean namesASecret(String text) {
        String name = text.toLowerCase(Locale.ROOT);
        return name.contains("secret") || name.contains("token") || name.contains("password");
    }

    private static List<String> secretsOnTheCommandLines(List<RenderedFile> files) {
        List<String> found = new ArrayList<>();
        for (RenderedFile file : files) {
            for (String line : file.content().lines().toList()) {
                Matcher option = OPTION.matcher(line);
                while (option.find()) {
                    String name = option.group(1);
                    if (namesASecret(name) && !name.startsWith("ledger.secrets.")) {
                        found.add(file.path() + ": --" + name);
                    }
                }
                Matcher environment = ENVIRONMENT.matcher(line);
                if (environment.matches() && namesASecret(environment.group(2))) {
                    found.add(file.path() + ": " + line.strip());
                }
            }
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6331")
    @Test
    @DisplayName("ARC-035: no rendered unit or service definition of a Linux server or of a Windows PC has an option or an environment assignment that carries a secret")
    void noRenderedFileCarriesASecretOnAnArgumentList() {
        List<RenderedFile> linux = DeployTestBeans.render(linuxServer());
        List<RenderedFile> windows = DeployTestBeans.render(windowsPc());

        assertThat(linux.stream().map(RenderedFile::content)).anyMatch(content -> content.contains("ExecStart="));
        assertThat(windows).isNotEmpty();
        assertThat(secretsOnTheCommandLines(linux)).isEmpty();
        assertThat(secretsOnTheCommandLines(windows)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6332")
    @Test
    @DisplayName("ARC-035: the scan sees a secret option and an environment assignment when a file has one (negative control)")
    void theScanSeesASecretWhenThereIsOne() {
        List<RenderedFile> bad = List.of(new RenderedFile("/etc/systemd/system/bad.service",
                """
                        ExecStart=/usr/bin/java -jar x.jar --ledger.jdbc.password=hunter2 --ledger.secrets.directory=/etc/x
                        Environment=LEDGER_ADMIN_TOKEN=abc
                        """));

        assertThat(secretsOnTheCommandLines(bad)).containsExactly("/etc/systemd/system/bad.service: --ledger.jdbc.password",
                "/etc/systemd/system/bad.service: Environment=LEDGER_ADMIN_TOKEN=abc");
    }
}
