// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;

/**
 * Per-transaction cache of locklessly read {@code project_rules_head} snapshots, keyed by {@link ProjectId}.
 * Carried on {@code WriteContext} (and shared across all operations inside a {@code BatchBuffer}) so every
 * operation in a transaction or batch evaluates against the exact same revision per project with a single read.
 */
public final class WorkRuleHeadCache {

    public record HeadSnapshot(String projectId, long revNo, @Nullable String sha256, RulesEnforce enforce,
            int activeRuleCount) {
    }

    private final Map<ProjectId, HeadSnapshot> entries = new HashMap<>();

    public HeadSnapshot getOrLoad(ProjectId projectId, Function<ProjectId, HeadSnapshot> loader) {
        HeadSnapshot cached = entries.get(projectId);
        if (cached != null) {
            return cached;
        }
        HeadSnapshot loaded = loader.apply(projectId);
        entries.put(projectId, loaded);
        return loaded;
    }
}
