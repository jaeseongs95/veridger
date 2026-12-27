// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** One read tool with valid minimal arguments against a {@link Seed}, and the actor of the seed whose grants let it read. */
public record ReadCase(String tool, Function<Seed, Object> arguments, Function<Actors, String> actor) {

    public ReadCase(String tool, Function<Seed, Object> arguments) {
        this(tool, arguments, Actors::author);
    }

    @Override
    public String toString() {
        return tool;
    }

    public Object call(Seed seed) {
        return arguments.apply(seed);
    }

    /** The actor of the seed that may make the call: the author, or for the review guidelines the reviewer. */
    public String actor(Seed seed) {
        return actor.apply(seed.actors());
    }

    /** The twenty read tools of the contract. */
    public static List<ReadCase> all() {
        return List.of(
                new ReadCase("ledger_get", seed -> new Calls.Ids(List.of(seed.issue(), seed.spec(), seed.task()))),
                new ReadCase("ledger_issue", seed -> new Calls.IdOnly(seed.issue())),
                new ReadCase("ledger_spec", seed -> new Calls.IdOnly(seed.spec())),
                new ReadCase("ledger_task", seed -> new Calls.IdOnly(seed.task())),
                new ReadCase("ledger_history", seed -> Map.of("project", seed.project(), "at_from", "2020-01-01T00:00:00Z")),
                new ReadCase("ledger_search", _ -> new Calls.Search(List.of("seed"))),
                new ReadCase("ledger_issues", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_specs", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_tasks", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_attention", _ -> new Calls.Nothing()),
                new ReadCase("ledger_stats", _ -> new Calls.Nothing()),
                new ReadCase("ledger_projects", _ -> new Calls.Nothing()),
                new ReadCase("ledger_codes", _ -> new Calls.Nothing()),
                new ReadCase("ledger_adr", seed -> new Calls.IdOnly(seed.adr())),
                new ReadCase("ledger_adrs", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_verification", seed -> new Calls.IdOnly(seed.verification())),
                new ReadCase("ledger_verifications", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_tests", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_rules", seed -> new Calls.ProjectOnly(seed.project())),
                new ReadCase("ledger_review_guidelines", _ -> new Calls.Nothing(), Actors::reviewer));
    }
}
