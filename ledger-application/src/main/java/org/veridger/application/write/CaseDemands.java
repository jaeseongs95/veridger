// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseDemandRepository.Demand;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.VisibleText;

/**
 * The test cases that a reviewer asks back while returning work: which ones may be named, and who may take a request back. The
 * {@link TestGate} holds the completion of the work until each of them is in its scope again and met.
 */
@Component
@RequiredArgsConstructor
class CaseDemands {

    private final TestCaseDemandRepository demands;
    private final TestScopeDropRepository drops;

    /** The owner of a test scope: an issue or a task. */
    static Owner owner(HistoryEntity entity, String id) {
        return new Owner(entity.name(), id);
    }

    /** The case numbers that a call gives in {@code path}, each once; null when it gives none. */
    static @Nullable List<String> named(String path, @Nullable List<@Nullable String> raw) {
        if (raw == null) {
            return null;
        }
        if (raw.isEmpty()) {
            throw ValidationException.invalid(path, ValidationReason.REQUIRED);
        }
        List<String> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            String at = path + "[" + i + "]";
            String number = VisibleText.text(at, raw.get(i), false, true);
            if (!TestCaseId.isValid(number)) {
                throw ValidationException.invalid(at, ValidationReason.TEST_ID_FORMAT, TestCaseId.FORM);
            }
            if (out.contains(number)) {
                throw ValidationException.invalid(at, ValidationReason.LISTED_TWICE, Objects.requireNonNull(number));
            }
            out.add(Objects.requireNonNull(number));
        }
        return List.copyOf(out);
    }

    /** Refuses a case that the work did not lose before it was met, or that it has again. */
    void requireDropped(Owner owner, String project, List<String> caseIds) {
        requireAmong(TransitionOperation.CASES_TO_RETURN, caseIds, drops.ofOwner(owner, project).stream().map(TestScopeDropRepository.Drop::caseId)
                .collect(Collectors.toUnmodifiableSet()), ValidationReason.CASE_NOT_DROPPED);
    }

    void demand(Owner owner, String project, List<String> caseIds, long historyId) {
        demands.replace(owner, project, caseIds, historyId);
    }

    /**
     * The cases that the return of {@code historyId} still asks for: all of them, or those of {@code only}, each of which must be
     * one of them.
     */
    List<String> ofReturn(Owner owner, long historyId, @Nullable List<String> only) {
        List<String> asked = demands.ofOwner(owner).stream().filter(d -> d.historyId() == historyId).map(Demand::caseId)
                .toList();
        if (only == null) {
            return asked;
        }
        requireAmong("cases", only, Set.copyOf(asked), ValidationReason.CASE_NOT_ASKED_BACK);
        return only;
    }

    void withdraw(Owner owner, List<String> caseIds) {
        demands.delete(owner, caseIds);
    }

    private static void requireAmong(String path, List<String> caseIds, Set<String> known, ValidationReason reason) {
        for (int i = 0; i < caseIds.size(); i++) {
            if (!known.contains(caseIds.get(i))) {
                throw ValidationException.invalid(path + "[" + i + "]", reason, caseIds.get(i));
            }
        }
    }
}
