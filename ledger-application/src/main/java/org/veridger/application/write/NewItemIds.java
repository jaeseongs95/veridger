// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.LongFunction;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.WriteGate;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** The ids of new issues, specifications and tasks, issued by the counters of the project or given by the caller. */
@Component
@RequiredArgsConstructor
class NewItemIds {

    private final WriteGate gate;
    private final IdAllocator ids;
    private final IssueRepository issues;
    private final SpecRepository specs;
    private final TaskRepository tasks;

    /** The id of a new issue: the next number of the project, or the one that the caller gave when it is that number. */
    IssueId issue(Project project, @Nullable String explicit) {
        if (explicit == null) {
            return IssueId.of(project.code(), ids.nextIssueNo(project.code()));
        }
        IssueId candidate = IssueId.of(explicit);
        if (!Objects.equals(candidate.projectCode(), project.code())) {
            throw prefixMismatch(explicit, project.code().value() + "-I-");
        }
        requireCanonical(explicit, candidate.number(), number -> IssueId.of(project.code(), number).value());
        if (issues.existsById(candidate)) {
            throw duplicate(HistoryEntity.ISSUE, explicit);
        }
        ids.takeIssueNo(project.code(), candidate.number()).ifPresent(next -> {
            throw idAhead(explicit, IssueId.of(project.code(), next).value());
        });
        return candidate;
    }

    /** The id of a new specification: the next number of the project, or the one that the caller gave when it is free. */
    SpecId spec(WriteContext ctx, Project project, @Nullable String explicit) {
        if (explicit == null) {
            return SpecId.issue(project.code(), ids.nextSpecNo(project.code()));
        }
        SpecId candidate = SpecId.of(explicit);
        if (candidate.number().isPresent() && candidate.numberIn(project.code()).isEmpty()) {
            throw prefixMismatch(explicit, project.code().value() + "-S-");
        }
        candidate.numberIn(project.code()).ifPresent(number -> requireCanonical(explicit, number,
                numberOfId -> SpecId.issue(project.code(), numberOfId).value()));
        specs.findByIdKey(candidate.key()).ifPresent(existing -> {
            throw taken(ctx, HistoryEntity.SPEC, project, existing.projectId(), existing.id().value(),
                    explicit);
        });
        OptionalLong explicitNumber = candidate.numberIn(project.code());
        if (explicitNumber.isPresent()) {
            ids.takeSpecNo(project.code(), explicitNumber.orElseThrow()).ifPresent(next -> {
                throw idAhead(explicit, SpecId.issue(project.code(), next).value());
            });
        }
        return candidate;
    }

    /** The id of a new task: the next number of the project, or the one that the caller gave when it is free. */
    TaskId task(WriteContext ctx, Project project, @Nullable String explicit) {
        if (explicit == null) {
            return TaskId.issue(project.code(), ids.nextTaskNo(project.code()));
        }
        TaskId candidate = TaskId.of(explicit);
        if (candidate.number().isPresent() && candidate.numberIn(project.code()).isEmpty()) {
            throw prefixMismatch(explicit, project.code().value() + "-T-");
        }
        candidate.numberIn(project.code()).ifPresent(number -> requireCanonical(explicit, number,
                numberOfId -> TaskId.issue(project.code(), numberOfId).value()));
        tasks.findByIdKey(candidate.key()).ifPresent(existing -> {
            throw taken(ctx, HistoryEntity.TASK, project, existing.projectId(), existing.id().value(),
                    explicit);
        });
        OptionalLong explicitNumber = candidate.numberIn(project.code());
        if (explicitNumber.isPresent()) {
            ids.takeTaskNo(project.code(), explicitNumber.orElseThrow()).ifPresent(next -> {
                throw idAhead(explicit, TaskId.issue(project.code(), next).value());
            });
        }
        return candidate;
    }

    private static void requireCanonical(String explicit, long number, LongFunction<String> canonical) {
        if (number < 1) {
            throw ValidationException.invalid("id", ValidationReason.MUST_BE_POSITIVE);
        }
        String written = canonical.apply(number);
        if (!Objects.equals(written, explicit)) {
            throw ValidationException.invalid("id", ValidationReason.ID_NOT_CANONICAL, written);
        }
    }

    private static ValidationException idAhead(String explicit, String nextId) {
        return new ValidationException(ValidationCode.ID_NUMBER_AHEAD, List.of(explicit, nextId),
                List.of(new ValidationIssue("id", ValidationReason.NUMBER_ABOVE_NEXT, List.of(nextId))), Map.of(), null);
    }

    /**
     * The refusal of an id that a record of {@code holder} has, in any case of its letters. A record of the project of the create,
     * or of one that the session may read, is a duplicate. For any other the refusal is that of an id of another project's
     * numbered form, which the session gets whether or not a record has it: it names no record, no project and no spelling.
     */
    private LedgerException taken(WriteContext ctx, HistoryEntity entity, Project project, ProjectId holder, String existing,
            String given) {
        if (Objects.equals(holder, project.id()) || gate.reads(ctx.session(), holder)) {
            return duplicate(entity, existing);
        }
        String letter = entity == HistoryEntity.SPEC ? "-S-" : "-T-";
        return prefixMismatch(given, project.code().value() + letter);
    }

    private static ValidationException prefixMismatch(String explicit, String prefix) {
        return new ValidationException(ValidationCode.ID_PREFIX_MISMATCH, List.of(explicit, prefix),
                List.of(new ValidationIssue("id", ValidationReason.MUST_START_WITH, List.of(prefix))), Map.of(), null);
    }

    private static ConflictException duplicate(HistoryEntity entity, String id) {
        return new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(entity.token(), id));
    }
}
