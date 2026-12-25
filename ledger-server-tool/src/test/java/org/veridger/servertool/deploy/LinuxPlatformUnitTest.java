// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.WellKnownAccount;
import org.veridger.servertool.deploy.DeployLayout.Platform;

/**
 * Unit tests for {@link LinuxPlatform} covering path resolution.
 */
@VeridgerKind("UNIT")
class LinuxPlatformUnitTest {

    private static final HostAccounts UNUSED_ACCOUNTS = new HostAccounts() {
        @Override
        public UserPrincipal user(FileSystem fileSystem, String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserPrincipal wellKnown(FileSystem fileSystem, WellKnownAccount account) {
            throw new UnsupportedOperationException();
        }

        @Override
        public GroupPrincipal group(FileSystem fileSystem, String name) {
            throw new UnsupportedOperationException();
        }
    };

    private final ServicePlatform linux = new LinuxPlatform(UNUSED_ACCOUNTS, new HostFiles(new DeployFiles()),
            new DeployFiles());

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6316")
    @Test
    @DisplayName("DEP-LP-01 LinuxPlatform puts a path of the host below the root that is given, and leaves it as it is without one")
    void aHostPathIsBelowTheGivenRoot(@TempDir Path root) {
        assertThat(linux.platform()).isEqualTo(Platform.LINUX);
        assertThat(linux.hostPath(root, "/etc/veridger")).isEqualTo(root.resolve("etc/veridger"));
        Path absTarget = root.resolve("etc/veridger").toAbsolutePath().normalize();
        assertThat(linux.hostPath(null, absTarget.toString())).isEqualTo(absTarget);
    }
}
