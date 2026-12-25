// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.ResidentFinder.Lookup;

/** Which running program a client takes. */
@VeridgerKind("UNIT")
class ResidentFinderTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7934")
    @Test
    @DisplayName("a live program of another build is one to replace for the hook, and the one to use for ledger-cli, also when it has come up while ledger-cli was about to start its own")
    void aProgramOfAnotherBuildIsReplacedByTheHookOnly(@TempDir Path folder) throws IOException {
        ClientSetup setup = ClientSetup.in(folder, ClientSetup.placeholderJars(folder));
        ResidentAddress other = new ResidentAddress(5555, ProcessHandle.current().pid(), setup.processes().startOfCurrent(),
                "another-build", ClientSetup.SECRET);
        setup.publish(other);

        assertThat(setup.finder().find(setup.jar().build())).isEqualTo(new Lookup.OtherBuild(other));
        assertThat(ResidentFinder.ofAnyBuild(setup.addressFile(), setup.processes()).find(setup.jar().build()))
                .isEqualTo(new Lookup.Usable(other));
    }
}
