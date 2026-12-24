// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;

/** Payload records of the architecture decision record tools ({@code ledger_adr_save}, {@code ledger_adr}, {@code ledger_adrs}). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AdrOutputs {

    /** The answer of {@code ledger_adr_save}: the record after the call and the records it superseded. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AdrSaved(@JsonProperty("status") WriteStatus status, @JsonProperty("id") String id,
            @JsonProperty("project_id") String projectId, @JsonProperty("adr_status") String adrStatus,
            @JsonProperty("version") long version,
            @JsonProperty("superseded") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> superseded,
            @JsonProperty("history_id") long historyId, @JsonProperty("author") String author,
            @JsonProperty("login") String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements WorkRuleOutputs.Noticeable<AdrSaved> {

        @Override
        public AdrSaved withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new AdrSaved(status, id, projectId, adrStatus, version, superseded, historyId, author, login,
                    notices);
        }
    }

    /** One record of {@code ledger_adrs}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AdrRow(@JsonProperty("id") String id, @JsonProperty("title") String title,
            @JsonProperty("status") String status, @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("superseded_by") @Nullable String supersededBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt) {
    }

    /** A record linked to an ADR. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Link(@JsonProperty("kind") String kind, @JsonProperty("id") String id,
            @JsonProperty("title") String title, @JsonProperty("state") String state) {
    }

    /** A record of the supersede chain: depth below 0 came before, 0 is the record read, above 0 came after. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChainEntry(@JsonProperty("id") String id, @JsonProperty("title") String title,
            @JsonProperty("status") String status, @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("depth") int depth) {
    }

    /** The detail of {@code ledger_adr} (and {@code adr_details} of {@code ledger_get}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Adr(@JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("title") String title, @JsonProperty("status") String status,
            @JsonProperty("context") String context, @JsonProperty("decision") String decision,
            @JsonProperty("alternatives") String alternatives, @JsonProperty("consequences") String consequences,
            @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("superseded_by") @Nullable String supersededBy,
            @JsonProperty("supersedes") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> supersedes,
            @JsonProperty("current") @Nullable String current, @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("origin_ref") @Nullable String originRef, @JsonProperty("version") long version,
            @JsonProperty("created_at") Instant createdAt, @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("links") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Link> links,
            @JsonProperty("milestones") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ReadOutputs.MilestoneRef> milestones,
            @JsonProperty("chain") List<ChainEntry> chain,
            @JsonProperty("chain_truncated") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean chainTruncated,
            @JsonProperty("recent_changes") List<ReadOutputs.ChangeSummary> recentChanges) {
    }

    public static AdrSaved saved(WriteResult.AdrResult r) {
        return new AdrSaved(r.status(), r.id(), r.projectId(), r.adrStatus(), r.version(), r.superseded(),
                r.historyId(), r.author(), r.login(), null);
    }

    public static AdrRow row(AdrReadService.AdrItem a) {
        return new AdrRow(a.id(), a.title(), a.status(), a.decidedAt(), a.supersededBy(), a.createdAt(),
                a.updatedAt());
    }

    public static Adr adr(AdrReadService.AdrDetail d) {
        return new Adr(d.id(), d.projectId(), d.title(), d.status(), d.context(), d.decision(), d.alternatives(),
                d.consequences(), d.decidedAt(), d.supersededBy(), d.supersedes(), d.chain().current(),
                d.ownerActorId(), d.originRef(), d.version(), d.createdAt(), d.updatedAt(), d.createdBy(),
                d.links().stream().map(l -> new Link(l.kind(), l.id(), l.title(), l.state())).toList(),
                ReadOutputs.milestoneRefs(d.milestones()),
                d.chain().entries().stream()
                        .map(e -> new ChainEntry(e.id(), e.title(), e.status(), e.decidedAt(), e.depth())).toList(),
                d.chain().truncated(),
                d.recentChanges().stream()
                        .map(c -> new ReadOutputs.ChangeSummary(c.id(), c.at(), c.author(), c.op(), c.reason()))
                        .toList());
    }
}
