// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneService.ItemRef;
import org.veridger.application.gate.Target;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;

record MilestoneLinks(Set<ItemRef> linked, Set<ItemRef> unlinked) {

    private static final int MAX_ITEMS = 200;

    static MilestoneLinks from(BatchOpInput.Milestone input) {
        Set<ItemRef> linked = selection("link_items", input.linkItems());
        Set<ItemRef> unlinked = selection("unlink_items", input.unlinkItems());
        if (linked.stream().anyMatch(unlinked::contains)) {
            throw ValidationException.invalid("unlink_items", ValidationReason.MUST_DIFFER_FROM, "link_items");
        }
        return new MilestoneLinks(linked, unlinked);
    }

    Stream<ItemRef> items() {
        return Stream.concat(linked.stream(), unlinked.stream());
    }

    List<Target> targets(ProjectId project, BatchOpInput.Milestone input) {
        Set<Scope> scopes = new LinkedHashSet<>();
        boolean moved = input.moveBeforeId() != null || input.moveAfterId() != null || input.moveTo() != null;
        // with a milestone id the name is the new name, so it may rename the milestone
        boolean renamed = input.milestoneId() != null && input.name() != null;
        if (Boolean.TRUE.equals(input.create()) || renamed || moved || input.description() != null
                || (linked.isEmpty() && unlinked.isEmpty())) {
            scopes.add(Boolean.TRUE.equals(input.create()) ? Scope.MILESTONE_CREATE : Scope.MILESTONE_UPDATE);
        }
        items().map(item -> item.entity().updateScope()).forEach(scopes::add);
        return scopes.stream().map(scope -> new Target(project, scope)).toList();
    }

    private static Set<ItemRef> selection(String path, BatchOpInput.@Nullable MilestoneItems groups) {
        Set<ItemRef> items = new LinkedHashSet<>();
        if (groups == null) {
            return items;
        }
        int count = 0;
        for (var group : groups.byEntity().entrySet()) {
            List<@Nullable String> ids = group.getValue();
            count += ids.size();
            if (count > MAX_ITEMS) {
                throw ValidationException.invalid(path, ValidationReason.MUST_HOLD_ITEMS, "0",
                        Integer.toString(MAX_ITEMS));
            }
            for (String id : ids) {
                String validated = group.getKey() == HistoryEntity.ISSUE ? IssueId.of(id).value()
                        : EntityId.of(id).value();
                items.add(new ItemRef(group.getKey(), validated));
            }
        }
        return items;
    }
}
