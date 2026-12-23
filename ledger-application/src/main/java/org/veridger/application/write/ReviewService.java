// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records verification decisions and independent returns for rework. The history carries the reviewer login.
 */
@Service
@Transactional
public class ReviewService {

    private final TransitionOperation transition;
    private final CorrectOperation correct;
    private final TestReviewOperation tests;

    public ReviewService(TransitionOperation transition, CorrectOperation correct, TestReviewOperation tests) {
        this.transition = transition;
        this.correct = correct;
        this.tests = tests;
    }

    /** A verdict on a record, or a decision on a held revision of a plan of test cases or on a waiver of a case. */
    public TransitionResult review(@Nullable String actor, TransitionCommand command) {
        if (TestReviewOperation.handles(command.entity())) {
            return tests.run(actor, Channel.REVIEWER, command);
        }
        return transition.run(actor, Channel.REVIEWER, command);
    }

    public CorrectResult reviewCorrect(@Nullable String actor, CorrectCommand command) {
        return correct.run(actor, Channel.REVIEWER, command);
    }
}
