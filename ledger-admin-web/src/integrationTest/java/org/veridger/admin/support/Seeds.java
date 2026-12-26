// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.VerificationCommand;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.model.BatchOpKind;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.ArchivedAttachment;
import org.veridger.testplatform.database.TestSql;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Rows for the page tests, made through the real services in a project of its own (so tests do not collide): the
 * author of the scenario holds the issue, spec, task, and deliverable grants, exactly as an installation does.
 */
@Component
@RequiredArgsConstructor
public class Seeds {

    public static final String AUTHOR = "claude:admin-test-author";
    public static final String REASON = "a reason that is long enough";

    /** A project and what was made in it. */
    public record Seeded(String project, String code) {

        public String issueId(int number) {
            return code + "-I-" + "0".repeat(4 - Integer.toString(number).length()) + number;
        }
    }

    private final AtomicInteger numbers = new AtomicInteger();
    private final ProjectService projects;
    private final GrantService grants;
    private final MilestoneService milestones;
    private final SaveService saves;
    private final TransitionService transitions;
    private final RecordCaseService cases;
    private final TestSyncService tests;
    private final BatchService batches;
    private final MutableClock clock;
    private final ObjectProvider<AttachmentFlow> uploads;
    private final AttachmentRepository archived;
    private final VerificationRepository verifications;
    private final TestSql jdbc;
    private final WorkRuleDraftService drafts;
    private final WorkRuleReadService rules;

    /** What the permission editor of the only project of a session sends as shown when the page is opened now. */
    public String shownGrants(String author) {
        return grants.live(author).stream().map(SessionGrant::id).sorted().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** The revision of the drafts of a set that its page sends when it is opened now. */
    public long shownDraftRev(String setCode) {
        return rules.findSet(setCode).draftRev();
    }

    /** Saves a draft of a set as the owner whose page shows the drafts as they are now. */
    public DraftItemView stageDraft(String setCode, DraftInput input) {
        return drafts.saveDraftAsOwner(setCode, input, shownDraftRev(setCode), TestOwners.OWNER);
    }

    /** Moves the clock on by a second, so rows made one after the other have different times. */
    public void tick() {
        clock.advance(java.time.Duration.ofSeconds(1));
    }

    /** Moves the clock of the application forward by the given time. */
    public void advance(java.time.Duration time) {
        clock.advance(time);
    }

    /** A new project of its own where the author may write issues, specifications, tasks, and deliverables. */
    public Seeded project() {
        int number = numbers.incrementAndGet();
        Seeded seeded = new Seeded("adm" + number, "ADM" + number);
        projects.add(new ProjectCommand(seeded.project(), seeded.code(), "Project " + number), TestOwners.OWNER);
        // the tests of other features complete items without verification records; the ones of the rule turn it on again
        jdbc.inTransaction(() -> verifications.setVerifyRequired(seeded.project(), false));
        grants.grant(new GrantCommand(AUTHOR, seeded.project(), GrantSets.tokens("issue", "spec", "task", "deliverable"),
                null, null), TestOwners.OWNER);
        return seeded;
    }

    /** Turns on the rule that completions of the project need a passing verification record (the default of a new project). */
    public void requireVerification(Seeded seeded) {
        jdbc.inTransaction(() -> verifications.setVerifyRequired(seeded.project(), true));
    }

    /** Turns that rule of the project on or off as the owner whose page shows the project as it is now. */
    public void setVerificationRequired(Seeded seeded, boolean required) {
        long version = projects.list().stream().filter(project -> seeded.project().equals(project.id().value())).findFirst()
                .orElseThrow().version();
        projects.setVerificationRequired(new VerificationCommand(seeded.project(), required, version), TestOwners.OWNER);
    }

    public String issue(Seeded seeded, String title) {
        return issue(seeded, AUTHOR, title);
    }

    public String issue(Seeded seeded, String author, String title) {
        return saves.save(author, new SaveCommand(UUID.randomUUID().toString(), "issue", null, 0L,
                issueFields(seeded, title), REASON)).id();
    }

    private static FieldsInput issueFields(Seeded seeded, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", seeded.project());
        fields.put("title", title);
        fields.put("category", "ARC");
        fields.put("severity", "P2");
        fields.put("symptom", "symptom of " + title);
        fields.put("root_cause", "cause of " + title);
        return fieldsOf(fields);
    }

    public String spec(Seeded seeded, String title) {
        return saves.save(AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "spec", null, 0L,
                specFields(seeded, title), REASON)).id();
    }

    private static FieldsInput specFields(Seeded seeded, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", seeded.project());
        fields.put("title", title);
        fields.put("summary", "summary of " + title);
        fields.put("acceptance_criteria", "acceptance of " + title);
        fields.put("priority", "P1");
        return fieldsOf(fields);
    }

    /** A specification with an id of its own. */
    public void spec(Seeded seeded, String id, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", seeded.project());
        fields.put("title", title);
        fields.put("summary", "summary of " + title);
        fields.put("acceptance_criteria", "acceptance of " + title);
        saves.save(AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "spec", id, 0L, fieldsOf(fields), REASON));
    }

    public String task(Seeded seeded, String title) {
        return saves.save(AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "task", null, 0L,
                taskFields(seeded, title), REASON)).id();
    }

    private static FieldsInput taskFields(Seeded seeded, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", seeded.project());
        fields.put("title", title);
        fields.put("purpose", "purpose of " + title);
        fields.put("success_condition", "success of " + title);
        return fieldsOf(fields);
    }

    /** A task with an id of its own (a free-text id: any case, with characters such as {@code / # ? :}). */
    public void task(Seeded seeded, String id, String title) {
        saves.save(AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "task", id, 0L, taskFields(seeded, title), REASON));
    }

    /** The id of the milestone of {@code name} in the project. */
    public String milestoneId(Seeded seeded, String name) {
        return milestones.list(seeded.project(), true).stream().filter(m -> java.util.Objects.equals(name, m.name()))
                .findFirst().orElseThrow().id();
    }

    /** A milestone of the project as a page that is opened now shows it, for a change by the service. */
    public ReadMilestone readMilestone(Seeded seeded, String milestoneId) {
        return new ReadMilestone(milestoneId, milestones.readiness(seeded.project(), true).stream()
                .filter(row -> row.id().equals(milestoneId)).findFirst().orElseThrow().version());
    }

    /** The version of {@link #readMilestone} as a form sends it. */
    public String milestoneVersion(Seeded seeded, String milestoneId) {
        return String.valueOf(readMilestone(seeded, milestoneId).version());
    }

    public void milestone(Seeded seeded, String name) {
        if (milestones.list(seeded.project(), true).stream().noneMatch(m -> java.util.Objects.equals(name, m.name()))) {
            milestones.add(seeded.project(), name, null);
        }
    }

    public String criterion(Seeded seeded, String suffix, String milestone, String criterionCode) {
        milestone(seeded, milestone);
        return saves.save(AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "criterion",
                criterionId(seeded, suffix), 0L, criterionFields(seeded, milestone, criterionCode), REASON)).id();
    }

    private static String criterionId(Seeded seeded, String suffix) {
        return seeded.code() + "-C-" + suffix;
    }

    private static FieldsInput criterionFields(Seeded seeded, String milestone, String criterionCode) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", seeded.project());
        fields.put("milestone_name", milestone);
        fields.put("code", criterionCode);
        fields.put("criterion_text", "criterion " + criterionCode);
        return fieldsOf(fields);
    }

    /** The issue that {@link #issue(Seeded, String)} saves, for {@link #saveAll}. */
    public static BatchOpInput newIssue(Seeded seeded, String title) {
        return new BatchOpInput.Save("issue", issueFields(seeded, title), REASON, null, 0L);
    }

    /** The specification that {@link #spec(Seeded, String)} saves, for {@link #saveAll}. */
    public static BatchOpInput newSpec(Seeded seeded, String title) {
        return new BatchOpInput.Save("spec", specFields(seeded, title), REASON, null, 0L);
    }

    /** The task that {@link #task(Seeded, String)} saves, for {@link #saveAll}. */
    public static BatchOpInput newTask(Seeded seeded, String title) {
        return new BatchOpInput.Save("task", taskFields(seeded, title), REASON, null, 0L);
    }

    /** The criterion that {@link #criterion} saves, for {@link #saveAll}; its milestone exists already. */
    public static BatchOpInput newCriterion(Seeded seeded, String suffix, String milestone, String criterionCode) {
        return new BatchOpInput.Save("criterion", criterionFields(seeded, milestone, criterionCode), REASON,
                criterionId(seeded, suffix), 0L);
    }

    /** The test case that {@link #testCase} saves, for {@link #saveAll}. */
    public static BatchOpInput newTestCase(Seeded seeded, String kind, String title, String milestone) {
        return new BatchOpInput.TestCaseSave(seeded.project(), null, null, kind, title, "Verify: " + title, null, null, null,
                null, null, null, "P2", null, null, null, List.of(milestone), null, REASON);
    }

    /** Saves new records in their order with as few writes as the server allows, for a test that needs hundreds of them. */
    public void saveAll(List<BatchOpInput> records) {
        for (int from = 0; from < records.size(); from += BatchOpKind.MAX_OPS_PER_BATCH) {
            int to = Math.min(records.size(), from + BatchOpKind.MAX_OPS_PER_BATCH);
            batches.batch(AUTHOR, UUID.randomUUID().toString(), records.subList(from, to));
        }
    }

    /** The fields of a save from the wire names of {@code raw}: a name that is not in it is not mentioned. */
    public static FieldsInput fieldsOf(Map<String, String> raw) {
        return new FieldsInput(
                patch(raw, "project_id"),
                patch(raw, "parent_id"),
                patch(raw, "title"),
                patch(raw, "category"),
                patch(raw, "severity"),
                patch(raw, "symptom"),
                patch(raw, "root_cause"),
                patch(raw, "summary"),
                patch(raw, "acceptance_criteria"),
                patch(raw, "priority"),
                patch(raw, "owner_actor_id"),
                patch(raw, "purpose"),
                patch(raw, "success_condition"),
                patch(raw, "origin_ref"),
                patch(raw, "origin_quote"),
                patch(raw, "milestone_name"),
                patch(raw, "goal_label"),
                patch(raw, "code"),
                patch(raw, "criterion_text"));
    }

    private static Patch<String> patch(Map<String, String> raw, String key) {
        return raw.containsKey(key) ? Patch.set(raw.get(key)) : Patch.absent();
    }

    /** A test case of the milestone of this name (the author holds {@code test_sync} on the project); returns its number. */
    public String testCase(Seeded seeded, String kind, String title, String milestone) {
        return tests.saveCase(AUTHOR, new TestCaseSaveCommand(UUID.randomUUID().toString(), seeded.project(), null, null, kind,
                title, "Verify: " + title, null, null, null, null, null, null, "P2", null, null, null,
                List.of(milestone), null, REASON)).id();
    }

    /** Syncs these tests as the whole {@code suite} of the project. */
    public void syncSuite(Seeded seeded, String suite, TestInput... suiteTests) {
        tests.sync(AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), seeded.project(), null, null, null, null, suite,
                List.of(suiteTests), "commit abc", REASON));
    }

    /** Moves an OPEN issue (version 1) to DISPUTED, with the given evidence text in the history row. */
    public void dispute(String issue, String evidence) {
        transitions.transition(AUTHOR, new TransitionCommand(UUID.randomUUID().toString(),
                "issue", issue, 1L, "DISPUTED", REASON, evidence, null, null, archivedAttachment()));
    }

    /** One file in a bundle seed upload. */
    public record BundleFile(String fileName, String mediaType, byte[] body) {
    }

    /** Uploads a single-file bundle through the real five-operation flow and returns the attachment id. */
    public String attachment(String fileName, String mediaType, byte[] body) {
        return bundle(List.of(new BundleFile(fileName, mediaType, body)));
    }

    /** Uploads a multi-file bundle through the real five-operation flow and returns the attachment id. */
    public String bundle(List<BundleFile> bundleFiles) {
        AttachmentFlow flow = uploads.getObject();
        List<UploadCommands.BeginFile> declared = new java.util.ArrayList<>(bundleFiles.size());
        for (BundleFile file : bundleFiles) {
            declared.add(new UploadCommands.BeginFile(file.fileName(), file.mediaType(), file.body().length,
                    Sha256.ofBytes(file.body()).hex()));
        }
        String key = "up-" + numbers.incrementAndGet() + "-" + UUID.randomUUID();
        UploadCommands.Begun begun = flow.begin(AUTHOR, new UploadCommands.Begin(key, declared, null));
        int chunk = org.veridger.application.attachment.AttachmentProperties.CHUNK_BYTES;
        for (int seq = 0; seq < bundleFiles.size(); seq++) {
            byte[] body = bundleFiles.get(seq).body();
            String uploadId = begun.files().get(seq).uploadId();
            long sequence = 0;
            for (int from = 0; from < body.length; from += chunk) {
                byte[] part = java.util.Arrays.copyOfRange(body, from, Math.min(body.length, from + chunk));
                String data = Base64.getEncoder().encodeToString(part);
                long number = sequence++;
                flow.chunk(AUTHOR, new UploadCommands.Chunk(uploadId, number, data, Sha256.ofBytes(part).hex()));
            }
        }
        return flow.finish(AUTHOR, begun.attachmentId()).attachmentId();
    }

    /** Moves an OPEN issue (version 1) to DISPUTED, the history row pointing to the attachment. */
    public void disputeWithAttachment(String issue, String attachmentId) {
        transitions.transition(AUTHOR, new TransitionCommand(UUID.randomUUID().toString(),
                "issue", issue, 1L, "DISPUTED", REASON, "https://ci.example.org/runs/1", "a".repeat(64), null,
                attachmentId));
    }

    /** Records an observation of an issue with the given evidence text. */
    public void observe(String issue, String observation, String evidence) {
        cases.recordCase(AUTHOR, new RecordCaseCommand(UUID.randomUUID().toString(), issue, observation,
                REASON, evidence, null, null, archivedAttachment()));
    }

    public String archivedAttachment() {
        return archivedAttachment(AUTHOR);
    }

    public String archivedAttachment(String actor) {
        return jdbc.inTransaction(() -> ArchivedAttachment.seed(archived, actor));
    }
}
