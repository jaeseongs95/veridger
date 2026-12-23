// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.domain.rule.DeliverableTarget;

/** One target of a verification record on the wire: {@code entity} ({@code issue}, {@code spec}, {@code task}) and {@code id}. */
public record VerificationTarget(
        @JsonProperty("entity") @Choice(from = DeliverableTarget.class) String entity,
        @JsonProperty("id") String id) {

    /** The targets as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static @Nullable List<RecordVerificationCommand.@Nullable TargetInput> inputs(
            @Nullable List<@Nullable VerificationTarget> targets) {
        if (targets == null) {
            return null;
        }
        List<RecordVerificationCommand.@Nullable TargetInput> out = new ArrayList<>(targets.size());
        for (@Nullable VerificationTarget t : targets) {
            out.add(t == null ? null : new RecordVerificationCommand.TargetInput(t.entity(), t.id()));
        }
        return Collections.unmodifiableList(out);
    }
}
