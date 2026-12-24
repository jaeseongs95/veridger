// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

/**
 * The authors that a {@link Scenario} grants scopes to, one for each role of the tests. Most scenarios use the same four
 * ({@link #COMMON}), each with grants on the project of the scenario. A test that looks at everything an author wrote, in whatever
 * project, needs authors that no other test writes as ({@link #of(String)}): tests of other classes may run at the same time.
 */
public record Actors(String author, String reviewer, String ruleProposer, String rulePublisher) {

    /** The authors of every scenario that does not ask for its own. */
    static final Actors COMMON = new Actors(Scenario.AUTHOR, Scenario.REVIEWER, Scenario.RULE_PROPOSER,
            Scenario.RULE_PUBLISHER);

    /** Authors that write in this project only. */
    static Actors of(String projectId) {
        return new Actors(Scenario.AUTHOR + "-" + projectId, Scenario.REVIEWER + "-" + projectId,
                Scenario.RULE_PROPOSER + "-" + projectId, Scenario.RULE_PUBLISHER + "-" + projectId);
    }
}
