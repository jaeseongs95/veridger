// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.SessionKey;

/** DOM-017, DOM-018, DOM-050, VRF-014: the transitions of a task and who reported it. */
class TaskTransitionTest {

    private static final Evidence EVIDENCE = Evidence.of("https://ci.example/run/1", null);

    private static final AuthorId ME = AuthorId.of("claude:me");

    private static final AuthorId OTHER = AuthorId.of("codex:other");

    private static void task(TaskState from, TaskState to, Evidence evidence, AuthorId actor, @Nullable AuthorId owner,
            TaskReports reports) {
        if (owner == null) {
            from.requireTransitionTo(to, evidence, actor.sessionKey(), reports);
        } else {
            from.requireTransitionTo(to, evidence, actor.sessionKey(), List.of(owner.sessionKey()), reports);
        }
    }

    @DisplayName("DOM-050: a task without owner and a task owned by another session agree")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom017_aTaskWithoutOwnerAndATaskOwnedByAnotherSessionAgree()")
    void dom017_aTaskWithoutOwnerAndATaskOwnedByAnotherSessionAgree() {
        TaskReports none = new TaskReports(List.of());
        assertThatCode(() -> TaskState.COMPLETED.requireTransitionTo(TaskState.VERIFIED, EVIDENCE,
                OTHER.sessionKey(), List.of(ME.sessionKey()), none)).doesNotThrowAnyException();
        assertThatCode(() -> TaskState.COMPLETED.requireTransitionTo(TaskState.VERIFIED, EVIDENCE,
                OTHER.sessionKey(), none)).doesNotThrowAnyException();
        assertThatCode(() -> TaskState.COMPLETED.requireTransitionTo(TaskState.VERIFIED, EVIDENCE,
                OTHER.sessionKey(), List.of(), none)).doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> TaskState.COMPLETED.requireTransitionTo(
                TaskState.VERIFIED, EVIDENCE, OTHER.sessionKey(), List.of(OTHER.sessionKey()), none));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> TaskState.COMPLETED.requireTransitionTo(
                TaskState.VERIFIED, EVIDENCE, OTHER.sessionKey(), List.of(new SessionKey(OTHER.value())), none));
    }

    @DisplayName("VRF-014: the verifier is no registrant and no reporter of the task at any time")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.vrf014_theVerifierIsNoRegistrantAndNoReporterOfTheTaskAtAnyTime()")
    void vrf014_theVerifierIsNoRegistrantAndNoReporterOfTheTaskAtAnyTime() {
        AuthorId creator = AuthorId.of("claude:creator");
        AuthorId owner = AuthorId.of("codex:owner");
        AuthorId first = AuthorId.of("claude:first");
        AuthorId second = AuthorId.of("codex:second");
        AuthorId reviewer = AuthorId.of("codex:reviewer");
        AuthorId independent = AuthorId.of("claude:independent");
        TaskReports history = new TaskReports(List.of(
                new TaskTransition(TaskState.ACTIVE, TaskState.COMPLETED, first),
                new TaskTransition(TaskState.COMPLETED, TaskState.VERIFIED, reviewer),
                new TaskTransition(TaskState.VERIFIED, TaskState.COMPLETED, reviewer),
                new TaskTransition(TaskState.ACTIVE, TaskState.COMPLETED, second)));
        List<SessionKey> registrants = List.of(creator.sessionKey(), owner.sessionKey());
        for (AuthorId refused : List.of(creator, owner, first, second)) {
            Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> TaskState.COMPLETED.requireTransitionTo(
                    TaskState.VERIFIED, EVIDENCE, refused.sessionKey(), registrants, history));
        }
        for (AuthorId allowed : List.of(reviewer, independent)) {
            assertThatCode(() -> TaskState.COMPLETED.requireTransitionTo(TaskState.VERIFIED, EVIDENCE,
                    allowed.sessionKey(), registrants, history)).doesNotThrowAnyException();
        }
        assertThatCode(() -> TaskState.COMPLETED.requireTransitionTo(TaskState.VERIFIED, EVIDENCE,
                creator.sessionKey(), List.of(), new TaskReports(List.of()))).doesNotThrowAnyException();
        assertThat(history.reportedBy(first.sessionKey())).isTrue();
        assertThat(history.reportedBy(second.sessionKey())).isTrue();
        assertThat(history.reportedBy(reviewer.sessionKey())).isFalse();
        assertThat(history.latestReporter()).contains(second.sessionKey());
    }

    @DisplayName("DOM-050: reports answer whether a session reported the task")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom018_reportsAnswerWhetherASessionReportedTheTask()")
    void dom018_reportsAnswerWhetherASessionReportedTheTask() {
        TaskReports history = new TaskReports(List.of(
                new TaskTransition(TaskState.ACTIVE, TaskState.COMPLETED, ME),
                new TaskTransition(TaskState.COMPLETED, TaskState.VERIFIED, OTHER)));
        assertThat(history.reportedBy(ME.sessionKey())).isTrue();
        assertThat(history.reportedBy(OTHER.sessionKey())).isFalse();
        assertThat(new TaskReports(List.of()).reportedBy(ME.sessionKey())).isFalse();
    }

    @DisplayName("DOM-017: task policy")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom017_taskPolicy()")
    void dom017_taskPolicy() {
        TaskReports none = new TaskReports(List.of());
        Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                () -> task(TaskState.PLANNED, TaskState.UNKNOWN, EVIDENCE, ME, null, none));
        Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                () -> task(TaskState.ACTIVE, TaskState.ACTIVE, EVIDENCE, ME, null, none));
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                () -> task(TaskState.ACTIVE, TaskState.COMPLETED, Evidence.NONE, ME, null, none));
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                () -> task(TaskState.VERIFIED, TaskState.ACTIVE, Evidence.NONE, OTHER, null, none));
        assertThatCode(() -> task(TaskState.VERIFIED, TaskState.ACTIVE, EVIDENCE, OTHER, null, none))
                .doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                () -> task(TaskState.ACTIVE, TaskState.VERIFIED, EVIDENCE, OTHER, null, none));
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED,
                () -> task(TaskState.COMPLETED, TaskState.VERIFIED, Evidence.NONE, OTHER, null, none));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION,
                () -> task(TaskState.COMPLETED, TaskState.VERIFIED, EVIDENCE, OTHER, OTHER, none));
        TaskReports reportedByMe = new TaskReports(
                List.of(new TaskTransition(TaskState.ACTIVE, TaskState.COMPLETED, ME)));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION,
                () -> task(TaskState.COMPLETED, TaskState.VERIFIED, EVIDENCE, ME, null, reportedByMe));
        assertThatCode(() -> task(TaskState.COMPLETED, TaskState.VERIFIED, EVIDENCE, OTHER, null, reportedByMe))
                .doesNotThrowAnyException();
    }

    @DisplayName("DOM-018: reporter is the latest report that did not come from verified")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom018_reporterIsTheLatestReportThatDidNotComeFromVerified()")
    void dom018_reporterIsTheLatestReportThatDidNotComeFromVerified() {
        TaskReports history = new TaskReports(List.of(
                new TaskTransition(TaskState.ACTIVE, TaskState.COMPLETED, ME),
                new TaskTransition(TaskState.COMPLETED, TaskState.VERIFIED, OTHER),
                new TaskTransition(TaskState.VERIFIED, TaskState.COMPLETED, OTHER)));
        assertThat(history.latestReporter()).contains(new SessionKey("claude:me"));
        assertThat(new TaskReports(List.of()).latestReporter()).isEmpty();
    }
}
