// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Comparator;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.value.ProjectId;

/**
 * The one order in which rows are locked across transactions:
 *
 * <ol>
 *   <li>{@code project} rows by {@link #PROJECT}</li>
 *   <li>the {@code project_attr_def} row whose default a change of the owner sets or relies on</li>
 *   <li>{@code ledger_session} rows (only the changes of grants, sessions and consents lock them, no write of an agent)</li>
 *   <li>Work-rule locks: {@code work_rule_lock} sentinel -> {@code work_rule_set} rows by the characters of their code ->
 *       {@code project_rules_head} rows by {@link #PROJECT} (no path that holds any of these pins a {@code project}
 *       afterward; write gates and {@code ledger_rules_ack} read {@code project_rules_head} without locking it)</li>
 *   <li>Entity rows ({@code issue -> spec -> task}, and {@code work_rule_proposal})</li>
 *   <li>{@code session_grant} rows by {@link #grant}; a write of a pipeline has no grant and locks the row of its credential here
 *       ({@code test_ci_token} or {@code test_oidc_trust})</li>
 *   <li>{@code common_code} direction locks by code text</li>
 *   <li>{@code test_ms_summary} rows by the id of their milestone</li>
 *   <li>{@code test_case} rows that a completion reads the state of without a milestone to hold them, by id</li>
 *   <li>Counters ({@code Counter})</li>
 * </ol>
 *
 * <p>No path relies on a database {@code ORDER BY} for lock ordering, because database collation may differ from Java
 * byte order.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LockOrder {

    /**
     * Projects by the characters of their id ({@code String.compareTo}). A project id is {@code [A-Za-z0-9_-]{1,64}}, so this
     * is the order of the bytes: {@code Zeta} before {@code _x} before {@code a-b} before {@code alpha}.
     */
    public static final Comparator<ProjectId> PROJECT = Comparator.comparing(ProjectId::value);

    /** Scopes by their stored names, independent of enum declaration order. */
    public static final Comparator<Scope> SCOPE = Comparator.comparing(Scope::name);

    /** The order of the grant rows of the callers' type: by project, then by scope. */
    public static <T> Comparator<T> grant(Function<T, ProjectId> project, Function<T, Scope> scope) {
        return Comparator.comparing(project, PROJECT).thenComparing(scope, SCOPE);
    }
}
