// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.SystemTray;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.ResidentProcess;
import org.veridger.hookclient.Wire;
import org.veridger.testing.HostShells;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;

/** The icon of the built program in the notification area of the desktop, and the program where it can have none. */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
class TrayIconProgramTest {

    /** Only bounds a program that hangs. */
    private static final Duration HANGS = Duration.ofSeconds(60);
    private static final String SHOWN = "the icon was given to the notification area: ";
    private static final String REMOVED = "the icon was removed from the notification area";
    private static final String NONE = "there is no notification area for the icon of the program";

    /** Waits until the program has asked for its icon, and returns its log. */
    private static String logOnceItAsked(Path log) throws Exception {
        Waits.untilOrFail("the icon or its absence in the log", HANGS, () -> {
            String text = Files.readString(log);
            return text.contains(SHOWN) || text.contains(NONE);
        });
        return Files.readString(log);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1630")
    @Test
    @DisplayName("the built program shows its icon with its version where the desktop has a notification area and removes it when it is stopped, and has none where it was started in a session of its own")
    void theProgramShowsItsIcon(HookJar jar) throws Exception {
        jar.prepareResident();

        Path file = Residents.stateFolders(jar.home()).getFirst().resolve("resident.log");
        String log = logOnceItAsked(file);
        ResidentAddress program = Residents.running(jar.home()).getFirst();
        // asked and not killed: a program that is killed cannot take its icon away
        new ResidentClient(new Wire(), (int) HANGS.toMillis(), new ResidentProcess()::isLive).stop(program);
        assertThat(Residents.awaitGone(program, HANGS.toMillis())).as("the program has ended").isTrue();
        String logAtTheEnd = Files.readString(file);

        // the client starts the program in a session of its own through the shell of the host
        if (SystemTray.isSupported() && !HostShells.hasPosixShell()) {
            assertThat(log).contains(SHOWN).containsPattern(SHOWN + ".*" + ProductVersion.current().text());
            assertThat(logAtTheEnd).contains(REMOVED);
        } else {
            assertThat(logAtTheEnd).contains(NONE).doesNotContain(REMOVED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1631")
    @Test
    @DisplayName("with a Java that has no screen the program has no icon and signs the calls of the hosts as before")
    void theHookAnswersWithoutAScreen(TestWorkspace workspace) throws Exception {
        CodexHost codex = new CodexHost();
        JsonNode input = Json.tree(Map.of("note", "x"));
        try (ResidentProbe probe = ResidentProbe.start(workspace, workspace.work().resolve("probe-state"),
                List.of("-Djava.awt.headless=true"), Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT", "INFO"))) {
            ResidentAddress address = probe.awaitAddress(HANGS)
                    .orElseThrow(() -> new AssertionError("the resident program did not get ready"));
            assertThat(logOnceItAsked(probe.log())).contains(NONE).doesNotContain(SHOWN);

            HookAnswer answer = probe.client().call(address, new HookCall(List.of("codex"),
                    codex.event(codex.toolName("issue_save"), input)));

            assertThat(answer.exit()).isZero();
            assertThat(new Run(answer.exit(), answer.stdout(), answer.stderr()).out()).contains("_hostAttestation");
        }
    }
}
