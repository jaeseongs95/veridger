// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URISyntaxException;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.files.ProcessAccount;

/** {@link Main#environment()} carries the process account from {@link ProcessAccount} and resolves the running java executable. */
class MainTest {

    @Test
    @DisplayName("Main.environment().userName() uses ProcessAccount.name() (including Windows domain prefix), not bare user.name")
    void environmentUsesProcessAccountName() throws URISyntaxException {
        ClientEnvironment env = Main.environment();
        assertThat(env.userName()).isEqualTo(ProcessAccount.name().orElse(""));
        assertThat(env.java()).isRegularFile();
        assertThat(Main.fallbackJava(System.getProperty("java.home"))).isRegularFile();
        assertThat(Main.fallbackJava(Path.of("missing-java-home").toString()).getFileName().toString())
                .isEqualTo("java.exe");
    }
}
