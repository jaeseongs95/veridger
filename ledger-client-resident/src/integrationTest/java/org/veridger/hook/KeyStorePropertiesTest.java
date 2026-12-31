// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.veridger.hook.keys.KeyFileReader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.hook.keys.KeyFolder;
import org.veridger.hook.keys.KeyStoreProperties;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyStore;
import org.veridger.hook.resident.ResidentAccountProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-051: the settings of the hook (the key folder, the home folder and the account) are bound by Boot into
 * {@link KeyStoreProperties} and {@code ResidentAccountProperties}: the environment variable {@code LEDGER_HOOK_KEY_DIR} still names the key folder, and the
 * defaults are the ones of the earlier versions. The environment of a test is a map in the place of the real one, so no
 * test depends on the machine's variables.
 */
@VeridgerKind("INT")
class KeyStorePropertiesTest {

    private static final Path KEYS = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("hook-key-dir");
    private static final Path HOME = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("hook-home");

    /** The two settings records alone: what the tests look at is how Boot binds them, not the application. */
    @EnableConfigurationProperties({KeyStoreProperties.class, ResidentAccountProperties.class})
    static class Settings {}

    private static ApplicationContextRunner runner(Map<String, Object> environment, String... properties) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withInitializer(context -> context.getEnvironment().getPropertySources().replace(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment)))
                .withUserConfiguration(Settings.class)
                .withPropertyValues(properties);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9395")
    @Test
    @DisplayName("HK-051 the environment variable LEDGER_HOOK_KEY_DIR (an absolute path) is the key folder, whatever the home folder is")
    void theEnvironmentVariableNamesTheKeyFolder() {
        assertThat(KeyFolder.ENVIRONMENT_VARIABLE).isEqualTo("LEDGER_HOOK_KEY_DIR");
        runner(Map.of(KeyFolder.ENVIRONMENT_VARIABLE, KEYS.toString()), "ledger.hook.user-home=" + HOME).run(context -> {
            assertThat(context).hasNotFailed();
            KeyStoreProperties settings = context.getBean(KeyStoreProperties.class);
            assertThat(settings.keyDir()).isEqualTo(KEYS.toString());
            assertThat(settings.folder()).isEqualTo(new KeyFolder.Usable(KEYS));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9396")
    @Test
    @DisplayName("HK-051 the variable absent or blank: the key folder is <home>/.veridger/host-keys")
    void withoutTheVariableTheHomeFolderDecides() {
        KeyFolder inHome = new KeyFolder.Usable(HOME.resolve(".veridger").resolve("host-keys"));
        runner(Map.of(), "ledger.hook.user-home=" + HOME).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(KeyStoreProperties.class).folder()).isEqualTo(inHome);
        });
        runner(Map.of(KeyFolder.ENVIRONMENT_VARIABLE, "  "), "ledger.hook.user-home=" + HOME).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(KeyStoreProperties.class).folder()).isEqualTo(inHome);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9397")
    @Test
    @DisplayName("HK-051 without the variable and without a home folder no key folder is named (Unconfigured), and the application still starts")
    void noFolderAtAll() {
        runner(Map.of(), "ledger.hook.user-home=").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(KeyStoreProperties.class).folder()).isInstanceOf(KeyFolder.Unconfigured.class);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9398")
    @Test
    @DisplayName("HK-051 the home folder is that of the process (user.home) and the account is the account of the process as the server and the command line tool know it (ProcessHandle: with its domain on Windows), not the bare user.name")
    void homeAndAccountAreThoseOfTheProcess() {
        runner(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();
            KeyStoreProperties settings = context.getBean(KeyStoreProperties.class);
            assertThat(settings.userHome()).isEqualTo(System.getProperty("user.home"));
            assertThat(context.getBean(ResidentAccountProperties.class).userName())
                    .isEqualTo(ProcessHandle.current().info().user().orElseThrow());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9399")
    @Test
    @DisplayName("an account named by the setting ledger.hook.user-name is used as it is")
    void anAccountGivenIsUsedAsItIs() {
        runner(Map.of(), "ledger.hook.user-name=someone").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ResidentAccountProperties.class).userName()).isEqualTo("someone");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9400")
    @Test
    @DisplayName("HK-051 a relative key folder does not stop the start: the key store refuses every load with FOLDER_UNAVAILABLE (HK-036)")
    void aRelativeFolderIsRefusedByTheStoreNotByTheStart() {
        runner(Map.of(KeyFolder.ENVIRONMENT_VARIABLE, "keys")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(KeyStoreProperties.class).folder()).isInstanceOf(KeyFolder.Rejected.class);
            HostKeyStore store = new HostKeyStore(context.getBean(KeyStoreProperties.class).folder(), TestStores.USER, new KeyFileReader());
            assertThatThrownBy(() -> store.load("ledger")).isInstanceOfSatisfying(HostKeyException.class,
                    refusal -> assertThat(refusal.reason()).isEqualTo(HostKeyException.Reason.FOLDER_UNAVAILABLE));
        });
    }
}
