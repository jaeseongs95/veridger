// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryWriter;
import org.veridger.database.repository.TestCaseSpecRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.VisibleText;

/**
 * The links between test cases and the specifications they check, for every operation that writes one: the creation of a case, a
 * link or unlink, and the move of a specification to another project, which ends its links. Both ends are of one project. Each
 * link and unlink is one history row of the case, with the specification as its owner. The caller holds the row of the project and
 * then the specifications ({@link #pin}).
 */
@Component
@RequiredArgsConstructor
public class TestCaseSpecs {

    /** The field that names the specifications of a new case. */
    static final String FIELD = "spec_ids";

    private final WriteGate gate;
    private final Rows rows;
    private final TestCaseSpecRepository links;
    private final HistoryWriter history;

    /** The ids of the {@code spec_ids} of a new case, each once and in the order in which they are pinned. */
    static List<SpecId> ids(@Nullable List<@Nullable String> input) {
        if (input == null) {
            return List.of();
        }
        TreeSet<SpecId> out = new TreeSet<>(Comparator.comparing(SpecId::value));
        for (int i = 0; i < input.size(); i++) {
            String path = FIELD + "[" + i + "]";
            String text = VisibleText.text(path, input.get(i), false, true);
            if (text == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            SpecId id = SpecId.of(text);
            if (!out.add(id)) {
                throw ValidationException.invalid(FIELD, ValidationReason.LISTED_TWICE, id.value());
            }
        }
        return List.copyOf(out);
    }

    /** The specifications that each of the cases is linked to. */
    Map<String, List<TestCaseSpecRepository.Link>> ofCases(String project, List<String> caseIds) {
        return links.specsOfCases(project, caseIds);
    }

    /** Pins the specifications of a new case, each of which must be one of {@code project}. */
    void pin(WriteContext ctx, ProjectId project, List<SpecId> specs) {
        for (SpecId spec : specs) {
            requireSameProject(ctx, project, ctx.pinSpec(rows, spec), spec, FIELD);
        }
    }

    /** Refuses a specification of another project than the case. */
    void requireSameProject(WriteContext ctx, ProjectId project, ProjectId specProject, SpecId spec, String field) {
        if (!Objects.equals(project, specProject)) {
            throw gate.elsewhere(ctx.session(), new Resolution.Found(specProject, HistoryEntity.SPEC.token(), spec.value()),
                    ValidationException.invalid(field, ValidationReason.TARGET_IN_OTHER_PROJECT, project.value()));
        }
    }

    /** Links the case to the specification; {@code NOTHING_CHANGES} when it is linked already. Returns the history row. */
    long link(WriteContext ctx, ProjectId project, String caseId, SpecId spec, Instant now, @Nullable Evidence evidence) {
        if (!links.link(new TestCaseSpecRepository.Link(project.value(), caseId, spec.value(), ctx.author().value(), now))) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        return append(ctx, project, caseId, spec, HistoryOp.LINK, evidence);
    }

    /** Takes the link away; {@code NOTHING_CHANGES} when there is none. Returns the history row. */
    long unlink(WriteContext ctx, ProjectId project, String caseId, SpecId spec, @Nullable Evidence evidence) {
        if (!links.unlink(project.value(), caseId, spec.value())) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        return append(ctx, project, caseId, spec, HistoryOp.UNLINK, evidence);
    }

    /** Ends every link of a specification that moves to another project, with a history row for each case. */
    void unlinkMoved(WriteContext ctx, SpecId spec) {
        for (TestCaseSpecRepository.Link link : links.unlinkSpec(spec.value())) {
            append(ctx, ProjectId.of(link.projectId()), link.caseId(), spec, HistoryOp.UNLINK, null);
        }
    }

    private long append(WriteContext ctx, ProjectId project, String caseId, SpecId spec, HistoryOp op,
            @Nullable Evidence evidence) {
        boolean ends = op == HistoryOp.UNLINK;
        ChangeSet changes = ChangeSet.empty().with("spec", ends ? spec.value() : null, ends ? null : spec.value());
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId, op, changes)
                .withOwner(spec.value()).withProject(project.value())
                .withMilestonesOf(new EntryMilestones.Item(HistoryEntity.TEST_CASE, caseId),
                        new EntryMilestones.Item(HistoryEntity.SPEC, spec.value()));
        return ctx.appendHistory(history, evidence == null ? entry : entry.withEvidence(evidence));
    }
}
