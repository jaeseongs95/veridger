// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.servertool.deploy.HostCommands.CommandResult;

@VeridgerKind("UNIT")
class ServiceStartHoldTest {

    /** The start types of the installed services, as {@code sc.exe} reports and changes them. */
    private final Map<String, String> services = new LinkedHashMap<>();
    private final List<String> refused = new ArrayList<>();

    @TempDir
    Path lib;

    private CommandResult sc(List<String> arguments) {
        String service = arguments.get(1);
        if (!services.containsKey(service)) {
            return new CommandResult(1060, "", "", false);
        }
        if (Objects.equals(arguments.getFirst(), "config")) {
            if (refused.contains(service)) {
                return new CommandResult(5, "", "", false);
            }
            services.put(service, Map.of("auto", "2   AUTO_START", "delayed-auto", "2   AUTO_START  (DELAYED)", "demand",
                    "3   DEMAND_START", "disabled", "4   DISABLED").get(arguments.get(3)));
            return new CommandResult(0, "", "", false);
        }
        // the labels are in the language of the system
        return new CommandResult(0, "        TYPE               : 10  WIN32_OWN_PROCESS\r\n        시작 유형          : "
                + services.get(service) + "\r\n        ERROR_CONTROL      : 1   NORMAL\r\n", "", false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8806")
    @Test
    @DisplayName("held services are disabled and released to the start type that each had; one that is not installed is left out")
    void theStartTypeOfEachServiceComesBack() throws Exception {
        services.put("a", "2   AUTO_START  (DELAYED)");
        services.put("b", "3   DEMAND_START");
        ServiceStartHold hold = new ServiceStartHold();

        for (String service : List.of("a", "b", "absent")) {
            hold.hold(this::sc, service, lib);
        }
        assertThat(services).containsOnly(Map.entry("a", "4   DISABLED"), Map.entry("b", "4   DISABLED"));
        // held again, as a run does before it takes new services back
        hold.hold(this::sc, "a", lib);
        hold.release(this::sc);

        assertThat(services).containsOnly(Map.entry("a", "2   AUTO_START  (DELAYED)"), Map.entry("b", "3   DEMAND_START"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8807")
    @Test
    @DisplayName("a service that the operator had disabled stays disabled and is said to be kept off, also after the release")
    void aServiceThatTheOperatorDisabledStaysDisabled() throws Exception {
        services.put("a", "4   DISABLED");
        ServiceStartHold hold = new ServiceStartHold();

        hold.hold(this::sc, "a", lib);
        hold.release(this::sc);

        assertThat(services).containsOnly(Map.entry("a", "4   DISABLED"));
        assertThat(hold.keptOff("a")).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8808")
    @Test
    @DisplayName("a service that cannot be released is named, and the others are released all the same")
    void oneRefusalDoesNotKeepTheOthersHeld() throws Exception {
        services.put("a", "2   AUTO_START");
        services.put("b", "2   AUTO_START");
        ServiceStartHold hold = new ServiceStartHold();
        hold.hold(this::sc, "a", lib);
        hold.hold(this::sc, "b", lib);
        refused.add("a");

        assertThatThrownBy(() -> hold.release(this::sc)).isInstanceOf(IOException.class).hasMessageContaining("config a ");

        assertThat(services).containsEntry("b", "2   AUTO_START");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8841")
    @Test
    @DisplayName("the start type of a service that a run left disabled comes back from the record of that run")
    void theRecordOfAnEndedRunBringsTheStartTypeBack() throws Exception {
        services.put("a", "2   AUTO_START  (DELAYED)");
        services.put("b", "3   DEMAND_START");
        ServiceStartHold ended = new ServiceStartHold();
        ended.hold(this::sc, "a", lib);
        ended.hold(this::sc, "b", lib);

        ServiceStartHold next = new ServiceStartHold();
        next.hold(this::sc, "a", lib);
        next.hold(this::sc, "b", lib);
        next.release(this::sc);

        assertThat(services).containsOnly(Map.entry("a", "2   AUTO_START  (DELAYED)"), Map.entry("b", "3   DEMAND_START"));
        assertThat(lib).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8852")
    @Test
    @DisplayName("a run that registered the services anew leaves no record: a service that the operator disables later stays disabled")
    void anEndedHoldLeavesNoRecord() throws Exception {
        services.put("a", "2   AUTO_START");
        ServiceStartHold installation = new ServiceStartHold();
        installation.hold(this::sc, "a", lib);
        // the registration gives the service its start type
        services.put("a", "2   AUTO_START");
        installation.end(lib);
        assertThat(lib).isEmptyDirectory();
        services.put("a", "4   DISABLED");

        ServiceStartHold next = new ServiceStartHold();
        next.hold(this::sc, "a", lib);
        next.release(this::sc);

        assertThat(next.keptOff("a")).isTrue();
        assertThat(services).containsOnly(Map.entry("a", "4   DISABLED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWB05")
    @Test
    @DisplayName("the record that an ended run left goes with the new registration, also when no service is installed to be held")
    void aLeftRecordGoesWhenNoServiceWasInstalled() throws Exception {
        Files.writeString(lib.resolve(ServiceStartHold.RECORD), "a=auto\n");
        ServiceStartHold installation = new ServiceStartHold();
        installation.hold(this::sc, "a", lib);

        installation.end(lib);

        assertThat(lib).isEmptyDirectory();
    }
}
