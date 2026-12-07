// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.screenshots;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.veridger.admin.support.MutableClock;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.TestOwners;

/**
 * The demo ledger of the README screenshots: one fictional project (a harbour emergency drill) with two milestones, issues,
 * specifications, tasks, release criteria, a decision record, verification records, deliverables and observed cases. Every row
 * is written through the services of the product, as the owner (project, categories, grants, milestones, the decision) or as an
 * agent session whose calls the signing hook of the test support signs: the rules of the states, the grants, the
 * independent review and the verification gate apply as they do in an installation. The clock stands still unless this class
 * moves it, so every run writes the same times, and the operation keys are fixed, so every run writes the same rows.
 *
 * <p>No name, address or identifier of a real person, project or ledger is used: the authors, the links and the texts are made up.
 */
@Component
class DemoLedger {

    static final String PROJECT = "harbor";
    static final String CODE = "HARBOR";
    static final String WORKER = "codex:drill-coordinator";
    static final String REVIEWER = "claude:drill-reviewer";
    static final String FIELD_DRILL = "1.2";
    static final String FULL_EXERCISE = "1.3";

    private final ProjectService projects;
    private final CommonCodeService codes;
    private final GrantService grants;
    private final MilestoneService milestones;
    private final SaveService saves;
    private final TransitionService transitions;
    private final ReviewService reviews;
    private final RecordCaseService cases;
    private final RecordDeliverableService deliverables;
    private final RecordVerificationService verifications;
    private final LinkService links;
    private final AdrService decisions;
    private final AttachmentFlow uploads;
    private final MutableClock clock;
    private int operations;

    DemoLedger(ProjectService projects, CommonCodeService codes, GrantService grants, MilestoneService milestones,
            SaveService saves, TransitionService transitions, ReviewService reviews, RecordCaseService cases,
            RecordDeliverableService deliverables, RecordVerificationService verifications, LinkService links,
            AdrService decisions, AttachmentFlow uploads, MutableClock clock) {
        this.projects = projects;
        this.codes = codes;
        this.grants = grants;
        this.milestones = milestones;
        this.saves = saves;
        this.transitions = transitions;
        this.reviews = reviews;
        this.cases = cases;
        this.deliverables = deliverables;
        this.verifications = verifications;
        this.links = links;
        this.decisions = decisions;
        this.uploads = uploads;
        this.clock = clock;
    }

    /** The ids that the screenshots open. */
    record Loaded(String issue) {
    }

    Loaded load() {
        owner();
        String handoff = issue("Recovery checklist misses the backup handoff", "OPS", "P2",
                "During the simulated radio outage, the incoming shift could not confirm who had taken over the secondary "
                        + "channel. Two teams repeated the same handoff.",
                "The checklist captured the outgoing lead's name but had no acknowledgment step for the incoming lead.",
                FIELD_DRILL);
        later(Duration.ofMinutes(45));
        cases.recordCase(WORKER, new RecordCaseCommand(key(), handoff,
                "The incoming crew repeated the transfer because the radio log showed no acknowledgment.",
                "Logged the observation from the drill.", "https://example.org/harbor-demo/observation-01", null, null,
                attachment(WORKER, "observation-01.txt", "Radio log: second handoff repeated, no acknowledgment.\n")));
        String contacts = issue("Night shift contact list is incomplete", "OPS", "P3",
                "Two duty officers of the night shift were missing from the printed contact list.",
                "The list was printed before the night shift changed last month.", FIELD_DRILL);
        String relay = issue("East basin relay drops long calls", "ARC", "P1",
                "Calls through the east basin relay end after about four minutes.",
                "The relay antenna was replaced with a model that has a shorter transmit limit.", FULL_EXERCISE);
        later(Duration.ofHours(2));

        String procedure = spec("Handoff acknowledgment procedure",
                "Every channel handoff is acknowledged by the incoming lead and written to the radio log.",
                "The drill log shows an acknowledgment for each handoff, with the time and both leads.", FIELD_DRILL);
        spec("Shelter access roster",
                "Each shelter names a duty lead and a reachable alternate for every shift.",
                "The roster lists two people per shelter and shift, and both can open the shelter.", FULL_EXERCISE);
        String rehearse = task("Rehearse the backup channel handoff",
                "Run the backup channel handoff twice with the revised checklist.",
                "Both crews hand over without repeating the transfer, and the log shows each acknowledgment.", FIELD_DRILL);
        String antenna = task("Replace the east relay antenna",
                "Install an antenna whose transmit limit covers the longest drill call.",
                "A twenty-minute test call through the east relay stays connected.", FULL_EXERCISE);
        String survey = task("Survey the east basin coverage",
                "Measure the signal at the six piers of the east basin before the antenna is chosen.",
                "Each pier has a recorded signal level and a pass or fail mark.", FULL_EXERCISE);
        link("issue_task", handoff, rehearse);
        link("issue_spec", handoff, procedure);
        link("spec_task", procedure, rehearse);
        link("issue_task", relay, antenna);
        later(Duration.ofHours(1));

        String communications = criterion("01", FIELD_DRILL, "RAD-01", "Communications",
                "Two crews demonstrate the backup channel handoff and confirm it in the log.");
        String staff = criterion("02", FIELD_DRILL, "OPS-02", "Staff readiness",
                "The night roster names a duty lead and a reachable alternate.");
        String shelter = criterion("03", FIELD_DRILL, "OPS-03", "Shelter access",
                "All shift leads can open the west shelter with the published access procedure.");
        String records = criterion("04", FIELD_DRILL, "REC-04", "Handoff records",
                "The drill log holds an independent confirmation of both shift changes.");
        String radio = criterion("05", FULL_EXERCISE, "RAD-05", "Radio coverage",
                "Audio from both piers is clear through the replacement antenna.");
        String contact = criterion("06", FULL_EXERCISE, "OPS-06", "Shelter access",
                "A second independent contact can authorize entry during the exercise.");
        link("criterion_task", communications, rehearse);
        link("criterion_issue", communications, handoff);
        link("criterion_spec", communications, procedure);
        link("criterion_issue", staff, contacts);
        link("criterion_task", shelter, rehearse);
        later(Duration.ofDays(1));

        // the procedure is written and in force for the drill; the antenna waits for the survey
        move("spec", procedure, 1, "ACTIVE", "The procedure is in use for the field drill.", null);
        move("task", rehearse, 1, "ACTIVE", "The rehearsal is scheduled for the morning shift.", null);
        move("task", antenna, 1, "ACTIVE", "Installation crew is on site.", null);
        long surveying = move("task", survey, 1, "ACTIVE", "Survey crew assigned for the east basin.", null);
        move("task", survey, surveying, "BLOCKED", "The survey boat is in repair until next week.", null);
        move("criterion", contact, 1, "PLANNED", "Planned for the full exercise.", null);
        move("criterion", radio, 1, "ACTIVE", "Testing starts once the antenna is installed.", null);
        later(Duration.ofHours(3));

        // the rehearsal: verified by a record, reported as done with its deliverable, waiting for the reviewer
        verify(rehearse, "task", "Ran the handoff twice with both crews and read the radio log.", "PASS");
        later(Duration.ofMinutes(30));
        String log = attachment(WORKER, "drill-log.txt", "Backup channel handoff, two runs, both acknowledged.\n");
        deliverables.recordDeliverable(WORKER, new RecordDeliverableCommand(key(), "task", rehearse, "document",
                "DRILL-LOG-11", "Recorded the drill log of the rehearsal.", "https://example.org/harbor-demo/drill-log",
                "Both crews handed over the backup channel with an acknowledgment each time.",
                "https://example.org/harbor-demo/review-11", "passed", null, true, log));
        later(Duration.ofHours(2));

        // the checklist issue: fixed, verified by a record, then confirmed by the independent reviewer
        verify(handoff, "issue", "Compared the revised checklist with the drill log of both crews.", "PASS");
        later(Duration.ofMinutes(20));
        String checklist = attachment(WORKER, "checklist.txt", "Revised recovery checklist with the acknowledgment step.\n");
        long resolved = deliverables.recordDeliverable(WORKER, new RecordDeliverableCommand(key(), "issue", handoff,
                "document", "DRILL-LOG-12", "Recorded the drill log and revised checklist.",
                "https://example.org/harbor-demo/drill-log",
                "The updated checklist records the incoming acknowledgment and a backup-channel time stamp.",
                "https://example.org/harbor-demo/review-12", "passed", null, true, checklist)).version();
        later(Duration.ofHours(1));
        review("issue", handoff, resolved, "VERIFIED", "Independent review confirmed both crews could reproduce the handoff.",
                "https://example.org/harbor-demo/review-12");
        later(Duration.ofHours(1));

        // the relay issue is disputed by the reviewer: the call limit is a setting, not the antenna
        transitions.transition(REVIEWER, new TransitionCommand(key(), "issue", relay, 1L, "DISPUTED",
                "The call limit looks like a relay setting rather than the antenna model.",
                "https://example.org/harbor-demo/relay-notes", null, null,
                attachment(REVIEWER, "relay-notes.txt", "Relay settings: call limit 240 seconds.\n")));
        later(Duration.ofHours(1));

        // the criteria of the field drill: met, not met, completed and waiting, active
        long communicating = move("criterion", communications, 1, "ACTIVE", "The handoff rehearsal is under way.", null);
        long communicationsDone = move("criterion", communications, communicating, "COMPLETED",
                "The rehearsal log shows both handoffs acknowledged.", "https://example.org/harbor-demo/drill-log");
        review("criterion", communications, communicationsDone, "MET",
                "Both acknowledgments are in the log with the time and both leads.",
                "https://example.org/harbor-demo/review-11");
        long collecting = move("criterion", staff, 1, "ACTIVE", "Collecting the night roster.", null);
        long staffDone = move("criterion", staff, collecting, "COMPLETED", "Submitted the night roster.",
                "https://example.org/harbor-demo/roster");
        review("criterion", staff, staffDone, "NOT_MET", "Two duty officers have no reachable alternate on the roster.",
                "https://example.org/harbor-demo/roster-review");
        long trying = move("criterion", shelter, 1, "ACTIVE", "Shift leads are trying the access procedure.", null);
        move("criterion", shelter, trying, "COMPLETED", "Every shift lead opened the west shelter once.",
                "https://example.org/harbor-demo/shelter-log");
        move("criterion", records, 1, "ACTIVE", "Collecting the confirmations of the shift changes.", null);
        later(Duration.ofHours(1));

        decision(procedure);
        return new Loaded(handoff);
    }

    /** What the owner sets up before agents write: the project, its categories, the grants and the milestones. */
    private void owner() {
        projects.add(new ProjectCommand(PROJECT, CODE, "Harbor Response Drill", "Harbor Response Drill"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", "OPS", "운영", "Operations", null, null, 2, "ACTIVE"), TestOwners.OWNER);
        grants.grant(new GrantCommand(WORKER, PROJECT, List.of("issue", "spec", "task", "deliverable",
                "verification_record", "adr_create", "adr_update"), null, "Drill coordinator"), TestOwners.OWNER);
        grants.grant(new GrantCommand(REVIEWER, PROJECT, List.of("verify", "issue_update"), null, "Independent reviewer"),
                TestOwners.OWNER);
        milestones.add(PROJECT, FIELD_DRILL, "Field drill");
        milestones.add(PROJECT, FULL_EXERCISE, "Full exercise");
        later(Duration.ofHours(1));
    }

    private String issue(String title, String category, String severity, String symptom, String cause, String milestone) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", PROJECT);
        fields.put("title", title);
        fields.put("category", category);
        fields.put("severity", severity);
        fields.put("symptom", symptom);
        fields.put("root_cause", cause);
        return save("issue", fields, "Logged the observation from the drill.", milestone);
    }

    private String spec(String title, String summary, String acceptance, String milestone) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", PROJECT);
        fields.put("title", title);
        fields.put("summary", summary);
        fields.put("acceptance_criteria", acceptance);
        fields.put("priority", "P2");
        fields.put("owner_actor_id", WORKER);
        return save("spec", fields, "Wrote down the procedure agreed after the drill.", milestone);
    }

    private String task(String title, String purpose, String success, String milestone) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", PROJECT);
        fields.put("title", title);
        fields.put("purpose", purpose);
        fields.put("success_condition", success);
        fields.put("owner_actor_id", WORKER);
        return save("task", fields, "Planned the work for the drill.", milestone);
    }

    private String criterion(String suffix, String milestone, String code, String goal, String text) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", PROJECT);
        fields.put("milestone_name", milestone);
        fields.put("code", code);
        fields.put("goal_label", goal);
        fields.put("criterion_text", text);
        return saves.save(WORKER, new SaveCommand(key(), "criterion", CODE + "-C-00" + suffix, 0L, fields(fields),
                "Agreed the release criterion with the drill lead.")).id();
    }

    private String save(String entity, Map<String, String> fields, String reason, String milestone) {
        String id = saves.save(WORKER, new SaveCommand(key(), entity, null, 0L, fields(fields), reason, milestone)).id();
        later(Duration.ofMinutes(5));
        return id;
    }

    private void link(String kind, String a, String b) {
        links.link(WORKER, new LinkCommand(key(), kind, a, b, "Connected the related records of the drill.", null));
    }

    /**
     * Moves a record as the worker and returns its new version; evidence, when there is one, is an address and a sealed note
     * of the worker.
     */
    private long move(String entity, String id, long version, String to, String reason, String evidence) {
        String note = evidence == null ? null : attachment(WORKER, "evidence.txt", reason + "\n");
        long moved = transitions.transition(WORKER, new TransitionCommand(key(), entity, id, version, to, reason, evidence,
                null, null, note)).version();
        later(Duration.ofMinutes(10));
        return moved;
    }

    /** The decision of the independent reviewer, with an address and a sealed note of the reviewer as its evidence. */
    private void review(String entity, String id, long version, String to, String reason, String evidence) {
        reviews.review(REVIEWER, new TransitionCommand(key(), entity, id, version, to, reason, evidence, null, null,
                attachment(REVIEWER, "review.txt", reason + "\n")));
        later(Duration.ofMinutes(10));
    }

    private void verify(String id, String entity, String method, String result) {
        verifications.recordVerification(WORKER, new RecordVerificationCommand(key(), PROJECT,
                List.of(new TargetInput(entity, id)), method,
                List.of(new ItemInput("Each handoff is acknowledged", "Read the radio log of both runs",
                        "An acknowledgment with time and both leads", "Found for every handoff", result)),
                result, "Recorded the verification of the drill.", null, "Harbor drill, west pier", null));
    }

    /** The decision record of the procedure, proposed by the worker and accepted by the owner at the console. */
    private void decision(String procedure) {
        var proposed = decisions.save(WORKER, new AdrSaveCommand(key(), null, null, PROJECT,
                "Acknowledge every channel handoff in writing",
                "Two crews repeated the same handoff during the field drill because nothing showed that it had been taken.",
                "The incoming lead acknowledges every channel handoff, and the acknowledgment is written to the radio log.",
                "A spoken confirmation only; a second radio check after each handoff.",
                "Each handoff takes about a minute longer; the log shows who holds each channel.", WORKER, null, null,
                null, null, List.of(new AdrSaveCommand.LinkInput("spec", procedure, null),
                        new AdrSaveCommand.LinkInput("milestone", FIELD_DRILL, null)),
                "Proposed the decision behind the handoff procedure."));
        decisions.change(TestOwners.OWNER, key(), proposed.id(), proposed.version(), "ACCEPTED",
                "Accepted for the field drill and the full exercise.");
    }

    /** Uploads one text file as a sealed attachment of the author through the five operations of the upload flow. */
    private String attachment(String author, String name, String content) {
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        UploadCommands.Begun begun = uploads.begin(author, new UploadCommands.Begin(key(),
                List.of(new UploadCommands.BeginFile(name, "text/plain", body.length, Sha256.ofBytes(body).hex())), null));
        if (body.length > AttachmentProperties.CHUNK_BYTES) {
            throw new IllegalArgumentException("a demo attachment is one chunk");
        }
        uploads.chunk(author, new UploadCommands.Chunk(begun.files().getFirst().uploadId(), 0L,
                Base64.getEncoder().encodeToString(body), Sha256.ofBytes(body).hex()));
        return uploads.finish(author, begun.attachmentId()).attachmentId();
    }

    private void later(Duration time) {
        clock.advance(time);
    }

    private String key() {
        operations++;
        return "demo-" + operations;
    }

    private static FieldsInput fields(Map<String, String> raw) {
        return new FieldsInput(patch(raw, "project_id"), patch(raw, "parent_id"), patch(raw, "title"),
                patch(raw, "category"), patch(raw, "severity"), patch(raw, "symptom"), patch(raw, "root_cause"),
                patch(raw, "summary"), patch(raw, "acceptance_criteria"), patch(raw, "priority"),
                patch(raw, "owner_actor_id"), patch(raw, "purpose"), patch(raw, "success_condition"),
                patch(raw, "origin_ref"), patch(raw, "origin_quote"), patch(raw, "milestone_name"),
                patch(raw, "goal_label"), patch(raw, "code"), patch(raw, "criterion_text"));
    }

    private static Patch<String> patch(Map<String, String> raw, String key) {
        return raw.containsKey(key) ? Patch.set(raw.get(key)) : null;
    }
}
