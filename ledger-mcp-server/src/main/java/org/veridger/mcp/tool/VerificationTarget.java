// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.domain.rule.DeliverableTarget;

/** One target of a verification record on the wire: {@code entity} ({@code issue}, {@code spec}, {@code task}) and {@code id}. */
public record VerificationTarget(
        @JsonProperty("entity") @Choice(from = DeliverableTarget.class) String entity,
        @JsonProperty("id") String id) {

    /** The targets as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static List<RecordVerificationCommand.TargetInput> inputs(List<VerificationTarget> targets) {
        return targets == null ? null : targets.stream()
                .map(t -> t == null ? null : new RecordVerificationCommand.TargetInput(t.entity(), t.id())).toList();
    }
}
