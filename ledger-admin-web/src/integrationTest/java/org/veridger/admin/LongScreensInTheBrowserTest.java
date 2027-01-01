// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.ConsolePages;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ReviewGuidelineService;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Device;
import org.veridger.testing.browser.TestBrowser;
import tools.jackson.databind.JsonNode;

/**
 * The screens that hold many records, in a browser. The records that fill them are of the whole server (the review guidelines,
 * shared rule sets, projects, sessions), so the class has a context and with it a database of its own: the other tests of the
 * console in a browser see none of them.
 */
@VeridgerKind("INT")
@AdminServerTest
// nothing reads the property: it keeps this class out of the context, and so out of the database, of the other classes
@TestPropertySource(properties = "admin.test.records-of-its-own=true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class LongScreensInTheBrowserTest {

    /** A window of a device, one that many people have. */
    private record Window(Device device, int width, int height) {
    }

    private static final List<Window> WINDOWS = List.of(new Window(Device.PHONE, 384, 832),
            new Window(Device.TABLET, 768, 1024), new Window(Device.DESKTOP, 1600, 900));

    @LocalServerPort
    private int port;

    private final Seeds seeds;
    private final GrantService grants;
    private final ProjectAttributeService attributes;
    private final ReviewGuidelineService guidelines;
    private final AttachmentStore attachmentStore;
    private final RecordDeliverableService deliverables;
    private final RecordVerificationService verifications;
    private final WorkRuleReadService workRulesRead;
    private final WorkRuleDraftService workRuleDrafts;
    private final WorkRulePublishService workRulePublish;
    private final WorkRuleSetService workRuleSets;
    private final WorkRuleWriteService workRuleWrites;

    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1440, 900);

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10774")
    @Test
    @DisplayName("the record coverage, the review guidelines, the rule sets, a verification record, the permissions of a session, the "
            + "files of an attachment and the rule proposals stay within a few windows and never scroll sideways when they hold many "
            + "records")
    void screensOfManyRecordsStayShort() throws Exception {
        lookAtScreensOfManyRecords(screensOfManyRecords());
    }

    /** A screen that holds many records, and a text of one of them, which tells that the screen shows them. */
    private record LongScreen(String address, String shows) {
    }

    private void lookAtScreensOfManyRecords(List<LongScreen> screens) throws Exception {
        List<String> problems = new ArrayList<>();
        for (Window window : WINDOWS) {
            int limit = window.device() == Device.PHONE ? 10 : 6;
            try (DevToolsBrowser browser = chrome.get().page(1440, 900)) {
                ConsolePages.signIn(browser, base(), window.device());
                for (LongScreen screen : screens) {
                    browser.open(base() + screen.address(), window.width(), window.height(), window.device());
                    ConsolePages.drawn(browser);
                    String where = screen.address() + " on a " + window.device();
                    assertThat(browser.evaluate("document.querySelector('main').innerText").asString()).as(where)
                            .contains(screen.shows());
                    measure(browser, window.width(), limit, where, problems);
                    // the tabs inside a tab are there once their tab is open
                    for (int tab = 0; tab < browser.evaluate("document.querySelectorAll('main [role=tab]').length").asInt(); tab++) {
                        browser.evaluate("document.querySelectorAll('main [role=tab]')[%d].click()".formatted(tab));
                        browser.settle();
                        measure(browser, window.width(), limit, where + ", tab " + tab, problems);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** Notes a page that is wider than its window, or longer than the given number of windows. */
    private static void measure(DevToolsBrowser browser, int width, int limit, String where, List<String> problems) {
        JsonNode page = browser.evaluate("""
                ({ width: document.documentElement.scrollWidth, windows: document.documentElement.scrollHeight / innerHeight })""");
        if (page.path("width").asInt() > width) {
            problems.add(where + " scrolls sideways: " + page.path("width").asInt() + "px in a window of " + width + "px");
        }
        if (page.path("windows").asDouble() >= limit) {
            problems.add(where + " is " + page.path("windows").asDouble() + " windows long, not less than " + limit);
        }
    }

    /** Makes the records of the screens. */
    private List<LongScreen> screensOfManyRecords() {
        Seeded project = seeds.project();
        String id = project.project();
        attributes.set(id, List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, id, List.of("test_sync", "test_scope", "verification_record"), null, null),
                TestOwners.OWNER);
        seeds.milestone(project, "1.0.0");
        seeds.saveAll(IntStream.rangeClosed(1, 40).<BatchOpInput>mapToObj(number -> new BatchOpInput.Save("spec",
                Seeds.fieldsOf(Map.of("project_id", id, "title", "Covered record with a title that takes some room " + number,
                        "summary", "s", "acceptance_criteria", "Works")), Seeds.REASON, null, 0L, "1.0.0", null)).toList());

        guidelines.save(IntStream.rangeClosed(1, 300)
                .mapToObj(number -> "## Guideline section " + number + "\n\nRead the whole record before the verdict.\n")
                .collect(Collectors.joining("\n")), guidelines.newest().map(ReviewGuidelines::version).orElse(0L),
                TestOwners.OWNER);

        List<String> sharedSets = new ArrayList<>();
        for (int number = 1; number <= 40; number++) {
            String set = "LS" + project.code() + "N" + number;
            workRuleSets.addSharedSet(set, "Long list set with a name that takes some room " + number, TestOwners.OWNER);
            sharedSets.add(set);
        }
        String ruleSet = sharedSets.getFirst();
        for (int number = 1; number <= 40; number++) {
            seeds.stageDraft(ruleSet, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "QUALITY",
                    null, null, null, number, "Long rule with a title that takes some room " + number, "The body of the rule."));
        }
        workRulePublish.publishAsOwner(ruleSet, "Many rules", null, TestOwners.OWNER);

        attachmentStore.prepare();
        String files = seeds.bundle(IntStream.rangeClosed(1, 30).mapToObj(number -> new Seeds.BundleFile(
                "long-screen-file-" + number + "-of-the-inspection-of-every-device.txt", "text/plain",
                ("file " + number).getBytes(StandardCharsets.UTF_8))).toList());
        for (int number = 1; number <= 8; number++) {
            String issue = seeds.issue(project, "An issue that names the same files, with a title that takes some room " + number);
            deliverables.recordDeliverable(Seeds.AUTHOR, RecordDeliverableCommand.of(UUID.randomUUID().toString(), "issue", issue,
                    "code_change", "shared-commit-" + number, Seeds.REASON, "https://example.org/commits/" + number,
                    "Change " + number, "https://example.org/ci/" + number, "passed", null, false, files));
        }

        List<TargetInput> targets = IntStream.rangeClosed(1, 40)
                .mapToObj(number -> new TargetInput("task", seeds.task(project, "Task of a long record " + number))).toList();
        for (int number = 1; number <= 30; number++) {
            verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(), id,
                    targets.subList(0, 1), "Earlier method " + number,
                    List.of(ItemInput.of("The task is done", "Read it", "done", "done", "PASS")), "PASS", Seeds.REASON, null,
                    "A desk", null));
        }
        String verification = verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), id, targets, "Long method: read each task.",
                IntStream.rangeClosed(1, 40).mapToObj(number -> ItemInput.of("Check item with a text that takes some room " + number,
                        "Read it", "done", "done", "PASS")).toList(),
                "PASS", Seeds.REASON, null, "A desk", List.of(files))).id();

        String host = "long" + project.code().toLowerCase(Locale.ROOT);
        String session = host + ":session-0";
        for (int number = 1; number <= 30; number++) {
            grants.grant(new GrantCommand(session, seeds.project().project(), List.of("read"), null, null), TestOwners.OWNER);
            grants.grant(new GrantCommand(host + ":session-" + number, id, List.of("read"), null, null), TestOwners.OWNER);
        }

        String projectSet = workRulesRead.findProjectSet(id).setCode();
        String proposer = "codex:" + host + "-proposer";
        grants.grant(new GrantCommand(proposer, id, List.of("rule_propose"), null, null), TestOwners.OWNER);
        for (int number = 1; number <= 40; number++) {
            var proposal = workRuleWrites.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(), id, projectSet,
                    "ADD", null, "Proposed rule with a title that takes some room " + number, "The body of the proposal.",
                    "SHOULD", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, "A proposal among many"));
            if (number % 2 == 0) {
                workRuleDrafts.decideProposalAsOwner(projectSet, proposal.proposalId(), false, Seeds.REASON, 0L,
                        seeds.shownDraftRev(projectSet), TestOwners.OWNER);
            }
        }

        return List.of(new LongScreen("/coverage?project=" + id + "&milestone=1.0.0", "Covered record"),
                new LongScreen("/reviews/guidelines", "Guideline section 1"),
                new LongScreen("/rule-sets", "Long list set"),
                new LongScreen("/rule-sets/" + ruleSet, "Long rule"),
                new LongScreen("/verifications/" + URLEncoder.encode(verification, StandardCharsets.UTF_8), "Long method"),
                new LongScreen("/grants?host=" + host + "&session=" + URLEncoder.encode(session, StandardCharsets.UTF_8), "session-0"),
                new LongScreen("/attachments/" + URLEncoder.encode(files, StandardCharsets.UTF_8) + "/details", "long-screen-file-"),
                new LongScreen("/projects/" + id + "/rules?tab=proposals", "Proposed rule"));
    }
}
