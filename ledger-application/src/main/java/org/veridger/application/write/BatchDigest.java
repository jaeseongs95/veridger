// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;

/**
 * Canonical digest of all operations in a {@code ledger_batch} request for receipt idempotency.
 */
final class BatchDigest {

    private BatchDigest() {
    }

    static Sha256 of(List<BatchOpInput> ops) {
        List<CanonicalPayload> items = new ArrayList<>();
        for (BatchOpInput op : ops) {
            items.add(operation(op));
        }
        return CanonicalPayload.digest("BATCH", CanonicalPayload.Fields.empty().with("ops",
                new CanonicalPayload.Items(items)));
    }

    static Sha256 milestoneReceipt(BatchOpInput.Milestone input) {
        return CanonicalPayload.digest("MILESTONE", milestonePayload(input));
    }

    private static CanonicalPayload operation(BatchOpInput op) {
        return switch (op) {
            case BatchOpInput.Save s -> CanonicalPayload.Fields.empty().text("op", "save").text("entity", s.entity())
                    .with("fields", fields(s.fields())).text("reason", s.reason()).text("id", s.id())
                    .text("expected_version", text(s.expectedVersion())).text("milestone", s.milestone())
                    .text("milestone_id", s.milestoneId());
            case BatchOpInput.Transition t -> CanonicalPayload.Fields.empty().text("op", "transition")
                    .text("entity", t.entity()).text("id", t.id()).text("expected_version", text(t.expectedVersion()))
                    .text("to", t.to()).text("reason", t.reason()).text("evidence_uri", t.evidenceUri())
                    .text("evidence_sha256", t.evidenceSha256()).text("merged_into", t.mergedInto())
                    .text("attachment_id", t.attachmentId())
                    .text("verification_waived_reason", t.verificationWaivedReason())
                    .text("tests_waived_reason", t.testsWaivedReason())
                    .text("rules_waived_reason", t.rulesWaivedReason());
            case BatchOpInput.RecordDeliverable d -> CanonicalPayload.Fields.empty().text("op", "record_deliverable")
                    .text("target_entity", d.targetEntity()).text("target_id", d.targetId()).text("kind", d.kind())
                    .text("deliverable_ref", d.deliverableRef()).text("reason", d.reason())
                    .text("location", d.location()).text("summary", d.summary()).text("check_ref", d.checkRef())
                    .text("check_result", d.checkResult()).text("checked_at", d.checkedAt())
                    .text("mark_done", text(d.markDone())).text("attachment_id", d.attachmentId())
                    .text("verification_waived_reason", d.verificationWaivedReason())
                    .text("tests_waived_reason", d.testsWaivedReason())
                    .text("rules_waived_reason", d.rulesWaivedReason());
            case BatchOpInput.RecordCase c -> CanonicalPayload.Fields.empty().text("op", "record_case")
                    .text("issue_id", c.issueId()).text("observation", c.observation()).text("reason", c.reason())
                    .text("evidence", c.evidence()).text("source_quote", c.sourceQuote())
                    .text("observed_at", c.observedAt()).text("attachment_id", c.attachmentId());
            case BatchOpInput.Link l -> CanonicalPayload.Fields.empty().text("op", "link").text("kind", l.kind())
                    .text("a", l.a()).text("b", l.b()).text("reason", l.reason()).text("remove", text(l.remove()));
            case BatchOpInput.Correct c -> CanonicalPayload.Fields.empty().text("op", "correct")
                    .text("history_id", text(c.historyId())).text("reason", c.reason())
                    .text("attachment_id", c.attachmentId());
            case BatchOpInput.Milestone m -> milestonePayload(m);
            case BatchOpInput.RecordVerification v -> verificationPayload(v);
            case BatchOpInput.TestScope t -> CanonicalPayload.Fields.empty().text("op", "test_scope")
                    .text("project_id", t.projectId()).text("entity", t.entity()).text("id", t.id())
                    .text("action", t.action()).text("milestone_id", t.milestoneId()).text("milestone", t.milestone())
                    .text("mode", t.mode()).text("kind", t.kind()).text("pattern", t.pattern())
                    .text("selector_no", text(t.selectorNo())).text("reason", t.reason());
            case BatchOpInput.TestWaiver w -> CanonicalPayload.Fields.empty().text("op", "test_waiver")
                    .text("project_id", w.projectId()).text("action", w.action()).text("milestone_id", w.milestoneId())
                    .text("milestone", w.milestone()).text("case_id", w.caseId())
                    .text("kind", w.kind()).text("waiver_id", w.waiverId())
                    .text("expected_version", text(w.expectedVersion())).text("reason", w.reason());
            case BatchOpInput.TestTag t -> CanonicalPayload.Fields.empty().text("op", "test_tag")
                    .text("project_id", t.projectId()).text("action", t.action()).text("code", t.code())
                    .text("name", t.name()).text("expected_version", text(t.expectedVersion())).text("reason", t.reason());
            case BatchOpInput.TestCaseSave tc -> CanonicalPayload.Fields.empty().text("op", "test_case_save")
                    .text("project_id", tc.projectId()).text("id", TestCaseSaveCommand.digestId(tc.id()))
                    .text("expected_version", TestCaseSaveCommand.digestVersion(tc.id(), tc.expectedVersion()))
                    .text("kind", tc.kind())
                    .text("title", tc.title()).text("purpose", tc.purpose()).text("preconditions", tc.preconditions())
                    .text("inputs", tc.inputs()).text("steps", tc.steps()).text("expected_result", tc.expectedResult())
                    .text("postconditions", tc.postconditions()).text("environment", tc.environment())
                    .text("priority", tc.priority()).with("tags", ids(tc.tags())).text("state", tc.state())
                    .with("milestone_ids", ids(tc.milestoneIds())).with("milestones", ids(tc.milestones()))
                    .with("spec_ids", ids(tc.specIds())).text("reason", tc.reason());
        };
    }

    private static CanonicalPayload.Fields verificationPayload(BatchOpInput.RecordVerification v) {
        CanonicalPayload.Items targets = v.targets() == null ? null : new CanonicalPayload.Items(v.targets().stream()
                .<CanonicalPayload>map(t -> t == null ? new CanonicalPayload.Items(List.of())
                        : CanonicalPayload.Fields.empty().text("entity", t.entity()).text("id", t.id()))
                .toList());
        CanonicalPayload.Items items = v.items() == null ? null : new CanonicalPayload.Items(v.items().stream()
                .<CanonicalPayload>map(i -> i == null ? new CanonicalPayload.Items(List.of())
                        : CanonicalPayload.Fields.empty().text("what", i.what()).text("how", i.how())
                                .text("expected", i.expected()).text("actual", i.actual()).text("outcome", i.outcome())
                                .text("rule_id", i.ruleId()))
                .toList());
        return CanonicalPayload.Fields.empty().text("op", "record_verification").text("project_id", v.projectId())
                .with("targets", targets).text("method_summary", v.methodSummary()).with("items", items)
                .text("result", v.result()).text("reason", v.reason()).text("performed_at", v.performedAt())
                .text("environment", v.environment()).with("attachment_ids", ids(v.attachmentIds()));
    }

    private static CanonicalPayload.Fields milestonePayload(BatchOpInput.Milestone input) {
        return CanonicalPayload.Fields.empty().text("op", "milestone").text("project_id", input.projectId())
                .text("name", input.name()).text("reason", input.reason()).text("create", text(input.create()))
                .text("milestone_id", input.milestoneId()).text("description", input.description())
                .text("move_before_id", input.moveBeforeId()).text("move_after_id", input.moveAfterId())
                .text("move_to", input.moveTo())
                .with("link_items", milestoneItems(input.linkItems())).with("unlink_items", milestoneItems(input.unlinkItems()));
    }

    private static CanonicalPayload.@Nullable Fields milestoneItems(BatchOpInput.@Nullable MilestoneItems items) {
        if (items == null) {
            return null;
        }
        CanonicalPayload.Fields fields = CanonicalPayload.Fields.empty();
        for (var entry : items.byEntity().entrySet()) {
            fields = fields.with(entry.getKey().token(), ids(entry.getValue()));
        }
        return fields;
    }

    private static CanonicalPayload.@Nullable Items ids(@Nullable List<@Nullable String> ids) {
        return ids == null ? null : new CanonicalPayload.Items(ids.stream()
                .<CanonicalPayload>map(id -> id == null ? new CanonicalPayload.Items(List.of())
                        : new CanonicalPayload.Text(id)).toList());
    }

    private static @Nullable CanonicalPayload fields(@Nullable FieldsInput input) {
        if (input == null) {
            return null;
        }
        CanonicalPayload.Fields fields = CanonicalPayload.Fields.empty();
        for (Map.Entry<String, Patch<String>> key : input.mentioned().entrySet()) {
            String value = key.getValue().orNull();
            fields = value == null ? fields.with(key.getKey(), new CanonicalPayload.Items(List.of()))
                    : fields.text(key.getKey(), value);
        }
        return fields;
    }

    private static @Nullable String text(@Nullable Object value) {
        return value == null ? null : value.toString();
    }
}
