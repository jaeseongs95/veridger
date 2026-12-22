// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.RulesAckResult;
import org.veridger.database.repository.WorkRuleAckRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;

/**
 * Signed acknowledgement of a project's current work-rule revision ({@code ledger_rules_ack}).
 * Requires any live grant on the target project, never acquires any lock on {@code project_rules_head}
 * (depends ONLY on {@link WorkRuleReadRepository} and {@link WorkRuleAckRepository}), and is idempotent across
 * distinct operation keys for the same {@code (project_id, author, rules_rev)}.
 */
@Component
public class RulesAckOperation extends WriteOperation<RulesAckCommand, RulesAckResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final WorkRuleReadRepository read;
    private final WorkRuleAckRepository ackRepo;
    private final HistoryWriter history;
    private final Clock clock;

    public RulesAckOperation(WriteGate gate, ReceiptService receipts, Rows rows, WorkRuleReadRepository read,
            WorkRuleAckRepository ackRepo, HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.RULES_ACK, RulesAckResult.class);
        this.gate = gate;
        this.rows = rows;
        this.read = read;
        this.ackRepo = ackRepo;
        this.history = history;
        this.clock = clock;
    }

    @Override
    protected boolean enforceRulesAck() {
        return false;
    }

    @Override
    protected Optional<ProjectId> anyGrantProject(RulesAckCommand c) {
        return Optional.of(rows.project(ProjectId.of(c.projectId())).id());
    }

    @Override
    protected Lookup resolve(RulesAckCommand c) {
        return Lookup.afterActor(() -> {
            rows.project(ProjectId.of(c.projectId()));
            return List.of();
        });
    }

    @Override
    protected Prepared<RulesAckResult> prepare(RulesAckCommand c) {
        ProjectId projectId = ProjectId.of(c.projectId());
        if (c.rulesRev() == null) {
            throw ValidationException.invalid("rules_rev", ValidationReason.REQUIRED);
        }
        if (c.rulesRev() < 0) {
            throw ValidationException.invalid("rules_rev", ValidationReason.OUT_OF_RANGE, "0",
                    Long.toString(Long.MAX_VALUE));
        }
        String sha = c.rulesSha256() == null || c.rulesSha256().isBlank() ? null : c.rulesSha256().trim();
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", projectId.value())
                .text("rules_rev", Long.toString(c.rulesRev()))
                .text("rules_sha256", sha);
        return new Prepared<>(payload, ctx -> execute(ctx, projectId, c.rulesRev(), sha));
    }

    private RulesAckResult execute(WriteContext ctx, ProjectId projectId, long rulesRev,
            @Nullable String rulesSha256) {
        HeadRow head = read.findHead(projectId.value())
                .orElse(new HeadRow(projectId.value(), 0L, null, 0L));
        boolean matchesRev = head.revNo() == rulesRev;
        boolean matchesSha = head.revNo() == 0 ? rulesSha256 == null : Objects.equals(head.sha256(), rulesSha256);
        if (!matchesRev || !matchesSha) {
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("project_id", List.of(projectId.value()));
            details.put("current_rev", List.of(Long.toString(head.revNo())));
            if (head.sha256() != null) {
                details.put("rules_sha256", List.of(head.sha256()));
            }
            throw new ConflictException(ConflictCode.RULES_REV_MISMATCH,
                    List.of(projectId.value(), Long.toString(head.revNo()), Objects.requireNonNullElse(head.sha256(), "-")))
                    .withDetails(details);
        }

        gate.authorizeAnyOnProject(ctx.author(), projectId);
        Instant now = clock.instant();
        boolean inserted = ackRepo.insertAckIfAbsent(projectId.value(), ctx.author().value(), head.revNo(),
                head.sha256(), now);
        Long historyId = null;
        if (inserted) {
            String entityId = projectId.value() + "|" + ctx.author().value() + "|" + head.revNo();
            ChangeSet changes = ChangeSet.empty()
                    .with("rules_rev", null, Long.toString(head.revNo()))
                    .with("rules_sha256", null, head.sha256());
            historyId = history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.RULE_ACK, entityId, HistoryOp.CREATE,
                    changes).withProject(projectId.value()));
        }
        return new RulesAckResult(WriteStatus.COMMITTED, projectId.value(), head.revNo(), head.sha256(), inserted,
                historyId, ctx.author().value(), ctx.login());
    }
}
