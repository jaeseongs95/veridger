// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.PurposeResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.PurposeId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Keeps the purposes of a project: what the product must let its users do, which end-to-end test cases check. An agent with the
 * grant {@code spec_create} proposes one, a new text for a confirmed one, or its retirement; a proposal is no standard yet. Only
 * the owner at the admin console confirms a proposal (a new text then takes the place of the old), refuses it, or retires a
 * confirmed purpose. A purpose is never deleted.
 *
 * <p>Locks the row of the project and the grant {@code spec_create} of the project. One history row of entity {@code purpose}
 * records each change.
 */
@Component
public class PurposeOperation extends WriteOperation<PurposeCommand, PurposeResult> {

    private static final String ENTITY = HistoryEntity.PURPOSE.token();
    private static final String RETIRE_PROPOSAL = "";

    private final PurposeRepository purposes;
    private final IdAllocator ids;

    PurposeOperation(WriteTools tools, PurposeRepository purposes, IdAllocator ids) {
        super(tools, ReceiptOperation.BATCH, PurposeResult.class);
        this.purposes = purposes;
        this.ids = ids;
    }

    @Override
    protected Resolution resolve(PurposeCommand c) {
        return Resolution.of(new Target(ProjectId.of(c.projectId()), Scope.SPEC_CREATE));
    }

    @Override
    protected Prepared<PurposeResult> prepare(PurposeCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        PurposeAction action = Tokens.parse("action", VisibleText.token(c.action()).toLowerCase(Locale.ROOT),
                PurposeAction.values());
        String id = c.id() == null ? null : PurposeId.of(c.id()).value();
        String text = TextRule.PURPOSE_TEXT.optional(c.text());
        requireShape(action, id, text, c.expectedVersion());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("action", action.token()).text("id", id).text("purpose_text", text)
                .text("expected_version", c.expectedVersion() == null ? null : c.expectedVersion().toString())
                .text("reason", c.reason());
        return new Prepared<>(payload, ctx -> {
            ctx.pinProject(rows(), project);
            ProjectCode code = rows().project(project).code();
            if (action.ownerOnly() && !ctx.session().console()) {
                throw ValidationException.invalid("action", ValidationReason.OWNER_ONLY, action.token());
            }
            if (!ctx.session().console()) {
                authorize(ctx, List.of(new Target(project, Scope.SPEC_CREATE)));
            }
            if (id == null) {
                return proposed(ctx, project.value(), code, Objects.requireNonNull(text));
            }
            PurposeRepository.Purpose row = purposes.find(id).filter(p -> Objects.equals(p.projectId(), project.value()))
                    .orElseThrow(() -> Rows.notFound(ENTITY, id));
            long expected = Objects.requireNonNull(c.expectedVersion());
            if (row.version() != expected) {
                throw Rows.versionConflict(ENTITY, id, expected, row.version());
            }
            return changed(ctx, row, next(ctx, row, action, text), expected);
        });
    }

    /** A new purpose takes text and no id; every other write names the purpose and the version it read. */
    private static void requireShape(PurposeAction action, @Nullable String id, @Nullable String text,
            @Nullable Long expectedVersion) {
        if (id == null) {
            if (action != PurposeAction.PROPOSE) {
                throw ValidationException.invalid("id", ValidationReason.REQUIRED);
            }
            if (text == null) {
                throw ValidationException.invalid("purpose_text", ValidationReason.REQUIRED);
            }
            if (expectedVersion != null) {
                throw ValidationException.invalid("expected_version", ValidationReason.EXISTS_ONLY_FOR, "id");
            }
            return;
        }
        if (expectedVersion == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        if (action == PurposeAction.PROPOSE && text == null) {
            throw ValidationException.invalid("purpose_text", ValidationReason.REQUIRED);
        }
        if (action != PurposeAction.PROPOSE && text != null) {
            throw ValidationException.invalid("purpose_text", ValidationReason.EXISTS_ONLY_FOR, PurposeAction.PROPOSE.token());
        }
    }

    private PurposeResult proposed(WriteContext ctx, String project, ProjectCode code, String text) {
        long no = ids.nextPurposeNo(code);
        Instant now = now();
        PurposeRepository.Purpose made = new PurposeRepository.Purpose(PurposeId.of(code, no).value(), project, no, text,
                PurposeState.PROPOSED, null, ctx.author().value(), now, null, null, 0L);
        purposes.insert(made);
        return recorded(ctx, made, HistoryOp.CREATE, ChangeSet.empty().with("purpose_text", null, text)
                .with("state", null, PurposeState.PROPOSED.name()));
    }

    /**
     * The purpose after the action. A proposal on a proposed purpose rewrites it; on a confirmed one it waits for the owner as
     * {@code proposed_text} (empty for a retirement). A retired purpose takes nothing.
     */
    private PurposeRepository.Purpose next(WriteContext ctx, PurposeRepository.Purpose row, PurposeAction action,
            @Nullable String text) {
        if (row.state() == PurposeState.RETIRED) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(row.state().name(), action.token()));
        }
        Instant now = now();
        String by = ctx.author().value();
        boolean proposed = row.state() == PurposeState.PROPOSED;
        return switch (action) {
            case PROPOSE -> proposed
                    ? with(row, Objects.requireNonNull(text), PurposeState.PROPOSED, null, by, now, null, null)
                    : with(row, row.text(), PurposeState.CONFIRMED, text, by, now, row.confirmedBy(), row.confirmedAt());
            case PROPOSE_RETIRE -> {
                if (proposed) {
                    throw new TransitionException(TransitionCode.TRANSITION_INVALID,
                            List.of(row.state().name(), action.token()));
                }
                yield with(row, row.text(), PurposeState.CONFIRMED, RETIRE_PROPOSAL, by, now, row.confirmedBy(),
                        row.confirmedAt());
            }
            case CONFIRM -> confirmed(row, by, now, action);
            case REFUSE -> proposed
                    ? with(row, row.text(), PurposeState.RETIRED, null, row.proposedBy(), row.proposedAt(), null, null)
                    : with(row, row.text(), PurposeState.CONFIRMED, null, row.proposedBy(), row.proposedAt(),
                            row.confirmedBy(), row.confirmedAt());
            case RETIRE -> with(row, row.text(), PurposeState.RETIRED, null, row.proposedBy(), row.proposedAt(),
                    row.confirmedBy(), row.confirmedAt());
        };
    }

    private static PurposeRepository.Purpose confirmed(PurposeRepository.Purpose row, String by, Instant now,
            PurposeAction action) {
        if (row.state() == PurposeState.PROPOSED) {
            return with(row, row.text(), PurposeState.CONFIRMED, null, row.proposedBy(), row.proposedAt(), by, now);
        }
        String asked = row.proposedText();
        if (asked == null) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(row.state().name(), action.token()));
        }
        return RETIRE_PROPOSAL.equals(asked)
                ? with(row, row.text(), PurposeState.RETIRED, null, row.proposedBy(), row.proposedAt(), by, now)
                : with(row, asked, PurposeState.CONFIRMED, null, row.proposedBy(), row.proposedAt(), by, now);
    }

    private static PurposeRepository.Purpose with(PurposeRepository.Purpose row, String text, PurposeState state,
            @Nullable String proposedText, String proposedBy, Instant proposedAt, @Nullable String confirmedBy,
            @Nullable Instant confirmedAt) {
        return new PurposeRepository.Purpose(row.id(), row.projectId(), row.purposeNo(), text, state, proposedText, proposedBy,
                proposedAt, confirmedBy, confirmedAt, row.version() + 1);
    }

    private PurposeResult changed(WriteContext ctx, PurposeRepository.Purpose row, PurposeRepository.Purpose after,
            long expected) {
        ChangeSet changes = ChangeSet.empty().withIfChanged("purpose_text", row.text(), after.text())
                .withIfChanged("state", row.state().name(), after.state().name())
                .withIfChanged("proposed_text", row.proposedText(), after.proposedText());
        if (changes.isEmpty()) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        if (!purposes.update(after, expected)) {
            long current = purposes.find(row.id()).map(PurposeRepository.Purpose::version).orElse(-1L);
            throw Rows.versionConflict(ENTITY, row.id(), expected, current);
        }
        return recorded(ctx, after, HistoryOp.EDIT, changes);
    }

    private PurposeResult recorded(WriteContext ctx, PurposeRepository.Purpose p, HistoryOp op, ChangeSet changes) {
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.PURPOSE, p.id(), op, changes).withOwner(p.id())
                .withProject(p.projectId()));
        return new PurposeResult(WriteStatus.COMMITTED, p.projectId(), p.id(), p.state().name(), p.version(), historyId,
                ctx.author().value(), ctx.login());
    }
}
