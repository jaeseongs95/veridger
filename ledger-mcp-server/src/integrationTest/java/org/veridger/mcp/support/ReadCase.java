// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** One read tool with valid minimal arguments against a {@link Seed}. */
public record ReadCase(String tool, Function<Seed, Object> arguments) {

    @Override
    public String toString() {
        return tool;
    }

    public Object call(Seed seed) {
        return arguments.apply(seed);
    }

    /** The twenty read tools of the contract. */
    public static List<ReadCase> all() {
        return List.of(
                new ReadCase("ledger_get", seed -> new Calls.Ids(List.of(seed.issue(), seed.spec(), seed.task()))),
                new ReadCase("ledger_issue", seed -> new Calls.IdOnly(seed.issue())),
                new ReadCase("ledger_spec", seed -> new Calls.IdOnly(seed.spec())),
                new ReadCase("ledger_task", seed -> new Calls.IdOnly(seed.task())),
                new ReadCase("ledger_criterion", seed -> new Calls.IdOnly(seed.criterion())),
                new ReadCase("ledger_history", seed -> Map.of("project", seed.project(), "at_from", "2020-01-01T00:00:00Z")),
                new ReadCase("ledger_search", _ -> new Calls.Search(List.of("first"))),
                new ReadCase("ledger_issues", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_specs", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_tasks", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_criteria", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_attention", _ -> new Calls.Nothing()),
                new ReadCase("ledger_stats", _ -> new Calls.Nothing()),
                new ReadCase("ledger_projects", _ -> new Calls.Nothing()),
                new ReadCase("ledger_codes", _ -> new Calls.Nothing()),
                new ReadCase("ledger_adr", seed -> new Calls.IdOnly(seed.adr())),
                new ReadCase("ledger_adrs", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_verification", seed -> new Calls.IdOnly(seed.verification())),
                new ReadCase("ledger_verifications", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_tests", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_rules", seed -> new Calls.ProjectOnly(seed.project())));
    }
}
