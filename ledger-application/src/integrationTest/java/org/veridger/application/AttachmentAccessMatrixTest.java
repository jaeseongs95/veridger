// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;

/**
 * who may read an attachment that a record of a project holds. The answer of the access check (the creator, or a
 * reader with a live grant on the project of a record that holds the attachment; the project of a deliverable row is the one
 * of the issue, spec or task it is about) is the same whether the attachment check counts the matching history rows or stops
 * at the first. The matrix is written so that it also passes on the code that counts.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentAccessMatrixTest {

    /** An attachment that is held by a record, and the author that uploaded and recorded it. */
    private record Linked(String creator, String attachmentId) {
    }

    private record Case(String name, Function<Scenario, Linked> link) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static String upload(Scenario s, String creator) {
        return Uploads.upload(s.bean(AttachmentFlow.class), creator, Uploads.body(300, 161)).attachmentId();
    }

    private static Linked deliverable(Scenario s, String entity, String id) {
        String attachment = upload(s, Scenario.AUTHOR);
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                new RecordDeliverableCommand(Scenario.uuid(), entity, id, "code_change", Scenario.ref('a'), Scenario.REASON,
                        "repo/e2e", "Deliverable summary", null, null, null, null, attachment));
        return new Linked(Scenario.AUTHOR, attachment);
    }

    private static Linked transition(Scenario s, String entity, String id, String to, @Nullable String evidence) {
        String attachment = upload(s, Scenario.AUTHOR);
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), entity, id, 1L, to, Scenario.REASON, evidence, null, null, attachment));
        return new Linked(Scenario.AUTHOR, attachment);
    }

    private static void observe(Scenario s, String issueId, String attachment) {
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), issueId, "seen", Scenario.REASON, null, null, null, attachment));
    }

    static Stream<Case> cases() {
        return Stream.of(
                new Case("issue deliverable", s -> deliverable(s, "issue", s.newIssue("i").id())),
                new Case("spec deliverable", s -> deliverable(s, "spec", s.newSpec("sp").id())),
                new Case("task deliverable", s -> deliverable(s, "task", s.newTask("t").id())),
                new Case("issue transition", s -> transition(s, "issue", s.newIssue("i").id(), "DISPUTED", Scenario.EVIDENCE)),
                new Case("issue case", s -> {
                    String attachment = upload(s, Scenario.AUTHOR);
                    observe(s, s.newIssue("i").id(), attachment);
                    return new Linked(Scenario.AUTHOR, attachment);
                }),
                new Case("spec transition", s -> transition(s, "spec", s.newSpec("sp").id(), "ACTIVE", null)),
                new Case("task transition", s -> transition(s, "task", s.newTask("t").id(), "ACTIVE", null)),
                new Case("issue review", s -> {
                    String id = s.newIssue("i").id();
                    s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("issue", id, 1, "RESOLVED", Scenario.EVIDENCE));
                    String attachment = upload(s, Scenario.REVIEWER);
                    s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(),
                            "issue", id, 2L, "VERIFIED", Scenario.REASON, Scenario.EVIDENCE, null, null, attachment));
                    return new Linked(Scenario.REVIEWER, attachment);
                }));
    }

    /** True when the actor reads the first bytes; false when the answer is the one of an attachment that does not exist. */
    private static boolean readable(Scenario s, String actor, String attachmentId) {
        Throwable failure = catchThrowable(() -> s.bean(AttachmentFlow.class).read(actor, attachmentId, 0, 0, 10));
        if (failure == null) {
            return true;
        }
        assertThat(failure).as("the refusal of %s", actor).isInstanceOf(LedgerException.class);
        assertThat(((LedgerException) failure).code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND);
        return false;
    }

    private static String readerOf(Scenario s, String... projects) {
        String actor = "claude:r" + Scenario.uuid().substring(0, 8);
        for (String project : projects) {
            s.grant(actor, project, "read");
        }
        return actor;
    }

    private static String writerOnlyOf(Scenario s, String... projects) {
        String actor = "claude:w" + Scenario.uuid().substring(0, 8);
        for (String project : projects) {
            s.grant(actor, project, "issue");
        }
        return actor;
    }

    /** The record no longer holds the attachment: its history row does not name it. */
    private static void unlink(Scenario s, String attachmentId) {
        s.ctx().tx(() -> s.ctx().jdbc().sql("UPDATE history SET attachment_id = NULL WHERE attachment_id = :attachmentId")
                .param("attachmentId", attachmentId).update());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8007")
    @ParameterizedTest
    @MethodSource("cases")
    @DisplayName("linked attachment requires Scope.READ on the record's project (even for creator; write-only is refused); after unlinking only the creator reads it")
    void theMatrixOfReaders(Case c, Scenario s) {
        Linked linked = c.link().apply(s);
        String sameProject = readerOf(s, s.projectId());
        String writeOnlySameProject = writerOnlyOf(s, s.projectId());
        String otherProject = readerOf(s, s.otherProject());

        assertThat(readable(s, linked.creator(), linked.attachmentId()))
                .as("the creator without read scope on the linked project").isFalse();
        assertThat(readable(s, writeOnlySameProject, linked.attachmentId()))
                .as("a write-only actor without read scope").isFalse();
        s.grant(linked.creator(), s.projectId(), "read");
        assertThat(readable(s, linked.creator(), linked.attachmentId())).as("the creator with read scope").isTrue();
        assertThat(readable(s, sameProject, linked.attachmentId())).as("a reader of the project").isTrue();
        assertThat(readable(s, otherProject, linked.attachmentId())).as("a reader of another project").isFalse();

        unlink(s, linked.attachmentId());

        assertThat(readable(s, linked.creator(), linked.attachmentId())).as("the creator, link removed").isTrue();
        assertThat(readable(s, sameProject, linked.attachmentId())).as("a reader of the project, link removed")
                .isFalse();
        assertThat(readable(s, otherProject, linked.attachmentId())).as("a reader of another project, link removed")
                .isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8008")
    @Test
    @DisplayName("a reader with grants on several projects reads the attachment when one of them holds the record; a reader with grants on several other projects does not")
    void aReaderOfSeveralProjects(Scenario s) {
        Linked linked = deliverable(s, "issue", s.newIssue("i").id());
        String second = s.otherProject();
        String third = s.otherProject();
        String holdsOne = readerOf(s, second, s.projectId(), third);
        String holdsNone = readerOf(s, second, third);

        assertThat(readable(s, holdsOne, linked.attachmentId())).isTrue();
        assertThat(readable(s, holdsNone, linked.attachmentId())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8009")
    @Test
    @DisplayName("an attachment that records of two projects hold is read by the readers of either project, and not by the reader of a third; the first row in the order of the id is not the only one asked")
    void anAttachmentHeldInTwoProjects(Scenario s) {
        String elsewhere = s.otherProject();
        s.grant(Scenario.AUTHOR, elsewhere, "issue", "task");
        Map<String, String> fields = s.issueFields("elsewhere");
        fields.put("project_id", elsewhere);
        String firstIssue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields)).id();
        String attachment = upload(s, Scenario.AUTHOR);
        observe(s, firstIssue, attachment);
        observe(s, s.newIssue("here").id(), attachment);
        String readerHere = readerOf(s, s.projectId());
        String readerElsewhere = readerOf(s, elsewhere);
        String readerThird = readerOf(s, s.otherProject());

        assertThat(readable(s, readerElsewhere, attachment)).as("the project of the first row").isTrue();
        assertThat(readable(s, readerHere, attachment)).as("the project of the second row").isTrue();
        assertThat(readable(s, readerThird, attachment)).as("a third project").isFalse();
    }
}
