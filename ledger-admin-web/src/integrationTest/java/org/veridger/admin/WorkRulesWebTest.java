// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.FlashMap;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.attestation.ProductVersion;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.PasskeyCeremonies;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.SoftwarePasskey;
import org.veridger.testing.TestOwners;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end verification of the admin web work-rules console ({@code /projects/{id}/rules}, {@code /rule-sets},
 * {@code /rule-sets/{code}}), project enforcement settings, CHECK-mode owner completion warnings and per-sign-in-method
 * passkey re-authentication for global rule sets. Headless Chromium checks that markup in a rule never runs, the
 * responsive layout across all 9 viewports, and the warnings of sensitive rule scopes on grants and OAuth consent.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = "ledger.admin.oauth.enabled=true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkRulesWebTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.MODULES);
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"wr-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final Pattern FORM_KEY = Pattern.compile("name=\"operationKey\" value=\"([0-9a-f-]{36})\"");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger SEQ = new AtomicInteger();

    private static final String RESOURCE_URI = "http://127.0.0.1:8765/mcp";
    private static final String CALLBACK_URI = "http://127.0.0.1:54321/oauth/callback";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private WorkRuleReadService workRulesRead;
    @Autowired
    private WorkRuleDraftService workRuleDrafts;
    @Autowired
    private WorkRulePublishService workRulePublish;
    @Autowired
    private WorkRuleSetService workRuleSets;
    @Autowired
    private WorkRuleWriteService workRuleWrites;
    @Autowired
    private LinkService links;
    @Autowired
    private GrantService grants;
    @Autowired
    private ProjectService projects;
    @Autowired
    private OAuthAdminService oauthAdmin;
    @Autowired
    private JdbcClient jdbc;

    /** The scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    private final Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser browser;

    WorkRulesWebTest(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, SCRIPTS, StaticAssets.STYLES);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 800);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7936")
    @Test
    @DisplayName("AC1 & AC2: owner adds 2 rules and publishes with RULE_PUBLISH audit; preview diff matches revision diff, NO_CHANGE disabled, VERSION_CONFLICT blocks stale publish")
    void ac1And2_addPublishPreviewConflictAndNoChange() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects/" + p.project() + "/rules");

        owner.perform(owner.form("/projects/" + p.project() + "/rules/drafts", Form.of(
                "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "title", "Run tests first", "level", "MUST", "phases", "BEFORE_COMPLETE",
                "role", "ALL", "kindCode", "QUALITY", "sortOrder", "10", "body", "Run the full test suite before completing."), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));

        owner.perform(owner.form("/projects/" + p.project() + "/rules/drafts", Form.of(
                "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "title", "Document changes", "level", "SHOULD", "phases", "GENERAL",
                "role", "AUTHOR", "kindCode", "DOCS", "sortOrder", "20", "body", "Update docs when behavior changes."), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));

        String previewHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=publish"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(previewHtml).contains("Run tests first", "Document changes", "Added (2)");
        long previewDraftRev = workRulesRead.findProjectSet(p.project()).draftRev();

        // Simulate concurrent draft edit in another window -> stale publish must fail VERSION_CONFLICT
        workRuleDrafts.saveDraftAsOwner(workRulesRead.findProjectSet(p.project()).setCode(),
                new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD", List.of("GENERAL"), "ALL", "PROCESS", null,
                        null, null, 30, "Third rule concurrently staged", "Added concurrently."),
                TestOwners.OWNER);
        String conflictHtml = owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(previewDraftRev),
                "reason", "Publish initial project work rules from preview"), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(conflictHtml).contains("Drafts changed after the preview was opened")
                .containsOnlyOnce("class=\"alert alert-danger\" role=\"alert\"");
        assertThat(workRulesRead.readRules(p.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isZero();

        // Re-read updated draft_rev and publish cleanly
        long freshDraftRev = workRulesRead.findProjectSet(p.project()).draftRev();
        owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(freshDraftRev),
                "reason", "Publish initial project work rules cleanly"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=revisions"));

        RulesSnapshot snap = workRulesRead.readRules(p.project(), null, null, true, null, "json", "en", null);
        assertThat(snap.rulesRev()).isEqualTo(1L);
        assertThat(snap.rules()).hasSize(3);

        Integer auditCount = jdbc.sql(
                "SELECT COUNT(*) FROM owner_audit WHERE operation = 'RULE_PUBLISH' AND subject = :code AND detail LIKE '%Publish initial project work rules cleanly%'")
                .param("code", workRulesRead.findProjectSet(p.project()).setCode())
                .query(Integer.class).single();
        assertThat(auditCount).isEqualTo(1);

        // Revision diff (0 -> 1) matches preview added rules
        String revHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=revisions&fromRev=0&toRev=1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(revHtml).contains("Run tests first", "Document changes", "Third rule concurrently staged");

        // Publish tab now shows NO_CHANGE and disables publish button; posting returns 409 NO_CHANGE
        String noChangeHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=publish"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(noChangeHtml).contains("No unpublished changes to publish");
        owner.perform(owner.form("/projects/" + p.project() + "/rules/publish", Form.of(
                "expectedDraftRev", Long.toString(workRulesRead.findProjectSet(p.project()).draftRev()),
                "reason", "Attempt empty publish should fail"), csrf))
                .andExpect(status().isConflict());
    }

    /** What the owner types into the form of a new rule; the key of the form is not in it. */
    private static MultiValueMap<String, String> newRule() {
        return Form.of("action", "ADD", "title", "Keep the build green", "level", "MUST", "phases", "GENERAL", "role", "ALL",
                "kindCode", "QUALITY", "sortOrder", "10", "body", "Fix a broken build before anything else.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10077")
    @Test
    @DisplayName("the form of a new rule sent twice with its key stages one draft")
    void aNewRuleSentTwiceIsStagedOnce() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(rules);
        MultiValueMap<String, String> form = newRule();
        form.add("operationKey", UUID.randomUUID().toString());

        owner.perform(owner.form(rules + "/drafts", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));
        owner.perform(owner.form(rules + "/drafts", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));

        assertThat(workRulesRead.draftsOfSet(p.code())).extracting(DraftItemView::title)
                .containsExactly("Keep the build green");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10078")
    @Test
    @DisplayName("the form of a new rule sent without a key is refused and stages nothing; it comes back with what was typed and "
            + "with a key")
    void aNewRuleWithoutAKeyIsRefused() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";

        String refused = owner.perform(owner.form(rules + "/drafts", newRule(), owner.csrfOf(rules)))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(workRulesRead.draftsOfSet(p.code())).isEmpty();
        assertThat(refused).contains("value=\"Keep the build green\"").containsPattern(FORM_KEY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10079")
    @Test
    @DisplayName("the forms that add, edit and retire a rule and the one that links a set carry a key each, on the page of a "
            + "project and of a shared set")
    void everyFormThatStagesADraftCarriesAKeyOfItsOwn() throws Exception {
        Seeded p = seeds.project();
        String shared = "KEY" + SEQ.incrementAndGet();
        workRuleSets.addSharedSet(shared, "Shared rules", TestOwners.OWNER);
        publishRule(p.code());
        publishRule(shared);
        Browser owner = Browser.signedIn(mvc);

        assertThat(formKeys(owner, "/projects/" + p.project() + "/rules")).hasSize(4).doesNotHaveDuplicates();
        assertThat(formKeys(owner, "/rule-sets/" + shared)).hasSize(3).doesNotHaveDuplicates();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10080")
    @Test
    @DisplayName("the form that links a set, sent again after the set was unlinked, does not link it again")
    void aLinkSentAgainDoesNotUndoTheUnlink() throws Exception {
        Seeded p = seeds.project();
        String shared = "LNK" + SEQ.incrementAndGet();
        workRuleSets.addSharedSet(shared, "Shared rules", TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(rules);
        MultiValueMap<String, String> form = Form.of("setCode", shared, "operationKey", UUID.randomUUID().toString());

        owner.perform(owner.form(rules + "/sets/link", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));
        assertThat(workRulesRead.linkedSetsOfProject(p.project())).hasSize(1);
        workRuleSets.unlinkSharedSet(p.project(), shared, TestOwners.OWNER);
        owner.perform(owner.form(rules + "/sets/link", form, csrf)).andExpect(redirectedUrl(rules + "?tab=rules"));

        assertThat(workRulesRead.linkedSetsOfProject(p.project())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10081")
    @Test
    @DisplayName("the form that takes the drafts back to a revision deletes no draft that was staged after its page was shown")
    void aRevertKeepsADraftThatItsPageDidNotShow() throws Exception {
        Seeded p = seeds.project();
        publishRule(p.code());
        Browser owner = Browser.signedIn(mvc);
        String rules = "/projects/" + p.project() + "/rules";
        String csrf = owner.csrfOf(rules);
        MultiValueMap<String, String> form = Form.of("revNo", "1", "expectedDraftRev",
                Long.toString(workRulesRead.findSet(p.code()).draftRev()));

        owner.perform(owner.form(rules + "/revert", form, csrf)).andExpect(redirectedUrl(rules + "?tab=publish"));
        workRuleDrafts.saveDraftAsOwner(p.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"),
                "ALL", "QUALITY", null, null, null, 20, "Written since", "The body of the rule."), TestOwners.OWNER);
        owner.perform(owner.form(rules + "/revert", form, csrf)).andExpect(status().isConflict());

        assertThat(workRulesRead.draftsOfSet(p.code())).extracting(DraftItemView::title)
                .containsExactlyInAnyOrder("Published rule", "Written since");
    }

    private void publishRule(String setCode) {
        workRuleDrafts.saveDraftAsOwner(setCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"),
                "ALL", "QUALITY", null, null, null, 10, "Published rule", "The body of the rule."), TestOwners.OWNER);
        workRulePublish.publishAsOwner(setCode, "Publish the rule of this set", null, TestOwners.OWNER);
    }

    /** The keys of the forms that the page shows. */
    private static List<String> formKeys(Browser owner, String page) throws Exception {
        String html = owner.perform(owner.get(page)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return FORM_KEY.matcher(html).results().map(found -> found.group(1)).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7937")
    @Test
    @DisplayName("AC3 & AC4: proposal ACCEPT stages draft without bumping rev, REJECT requires reason, and XSS script payload never executes in headless browser")
    void ac3And4_proposalsAndHeadlessXssSafety() throws Exception {
        Seeded p = seeds.project();
        String proposer = "codex:wr-prop-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());

        String xssBody = "<script>window.__xss=1</script><img src=x onerror=\"window.__xss=2\">Plain line 2";
        var prop1 = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "XSS test <b>title</b>", xssBody, "MUST", List.of("GENERAL"), "ALL", "SECURITY", null, null,
                        null, "Proposal with raw HTML script payload"));
        var prop2 = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Rejectable proposal", "Body for rejection test", "SHOULD", List.of("GENERAL"), "ALL", "DOCS",
                        null, null, null, "Reason for second proposal"));

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects/" + p.project() + "/rules?tab=proposals");
        String proposalsHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=proposals"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(proposalsHtml).contains("Agent-authored proposal")
                .contains("&lt;script&gt;window.__xss=1&lt;/script&gt;")
                .doesNotContain("<script>window.__xss=1</script>");

        // Headless Chromium verification: script payload MUST NOT execute
        JsonNode xssResult = runInBrowser(proposalsHtml, """
                window.wrDone({ xssFlag: window.__xss || null,
                  hasEscapedText: document.body.textContent.includes("<script>window.__xss=1</script>") });
                """);
        assertThat(xssResult.get("xssFlag").isNull()).isTrue();
        assertThat(xssResult.get("hasEscapedText").asBoolean()).isTrue();

        // ACCEPT stages draft without advancing project rules rev
        owner.perform(owner.form("/projects/" + p.project() + "/rules/proposals/" + prop1.proposalId() + "/decide",
                Form.of("decision", "ACCEPT", "expectedVersion", "0", "reason", "Accepting into staged draft"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=proposals"));
        assertThat(workRulesRead.readRules(p.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isZero();
        assertThat(workRulesRead.draftsOfSet(projectSet.setCode())).hasSize(1);

        // REJECT without reason is refused (400), with 10+ char reason succeeds
        String decide = "/projects/" + p.project() + "/rules/proposals/" + prop2.proposalId() + "/decide";
        owner.perform(owner.form(decide,
                Form.of("decision", "REJECT", "expectedVersion", "0", "reason", "short"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form(decide,
                Form.of("decision", "REJECT", "expectedVersion", "0", "reason", "Out of scope for this project ruleset"), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=proposals"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7938")
    @Test
    @DisplayName("AC5, AC6, AC10: shared set lifecycle, linked projects read-only view, shared-set proposals, and passkey re-auth for global toggle/publish + RULES_LIMIT")
    void ac5_6_10_sharedSetsAndGlobalPasskeyReauth() throws Exception {
        Seeded p1 = seeds.project();
        Seeded p2 = seeds.project();
        Browser owner = PasskeyCeremonies.signIn(mvc, TestPasskeys.OWNER);
        String csrf = owner.csrfOf("/rule-sets");
        String code = "SHR" + SEQ.incrementAndGet();

        // Create shared set
        owner.perform(owner.form("/rule-sets", Form.of("code", code, "name", "Shared Coding Standards"), csrf))
                .andExpect(redirectedUrl("/rule-sets"));

        // Add draft & publish on /rule-sets/{code} (non-global needs no re-auth)
        owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "title", "No secrets in repo", "level", "MUST", "phases", "GENERAL",
                "role", "ALL", "kindCode", "SECURITY", "sortOrder", "10", "body", "Never commit credentials."), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"));
        long draftRev = workRulesRead.findSet(code).draftRev();
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(draftRev),
                "reason", "Initial publish of shared security rule set"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));

        // Link to p1 and p2
        owner.perform(owner.form("/projects/" + p1.project() + "/rules/sets/link", Form.of("setCode", code,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p1.project() + "/rules?tab=rules"));
        owner.perform(owner.form("/projects/" + p2.project() + "/rules/sets/link", Form.of("setCode", code,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p2.project() + "/rules?tab=rules"));

        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(1L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(1L);

        // Project rules tab shows shared rule with link to /rule-sets/{code} and NO edit control for shared rule
        String p1Html = owner.perform(owner.get("/projects/" + p1.project() + "/rules"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(p1Html).contains("No secrets in repo", "/rule-sets/" + code, "Shared set rule")
                .doesNotContain("edit-title-" + code + "-R-0001");

        // Shared set proposal decided on /rule-sets/{code}
        String proposer = "codex:wr-shr-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p1.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        var sharedProp = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p1.project(), code, "ADD", null,
                        "Shared doc hint", "Link ADRs from specs.", "SHOULD", List.of("GENERAL"), "ALL", "DOCS", null,
                        null, null, "Helpful shared rule proposal"));
        owner.perform(owner.form("/rule-sets/" + code + "/proposals/" + sharedProp.proposalId() + "/decide",
                Form.of("decision", "ACCEPT", "expectedVersion", "0", "reason", "Accepting shared proposal"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=proposals"));

        // Publish updated shared set -> BOTH linked projects advance together to rev 2
        long draftRev2 = workRulesRead.findSet(code).draftRev();
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(draftRev2),
                "reason", "Publish second shared rule to both projects"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));
        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(2L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(2L);

        // Unlink from p1 & p2 -> both bump to rev 3
        owner.perform(owner.form("/projects/" + p1.project() + "/rules/sets/unlink", Form.of("setCode", code), csrf))
                .andExpect(redirectedUrl("/projects/" + p1.project() + "/rules?tab=rules"));
        owner.perform(owner.form("/projects/" + p2.project() + "/rules/sets/unlink", Form.of("setCode", code), csrf))
                .andExpect(redirectedUrl("/projects/" + p2.project() + "/rules?tab=rules"));
        assertThat(workRulesRead.readRules(p1.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(3L);
        assertThat(workRulesRead.readRules(p2.project(), null, null, true, null, "json", "en", null).rulesRev())
                .isEqualTo(3L);

        // AC6: Enable all_projects WITHOUT passkey re-auth -> 403 REAUTH_REQUIRED
        owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                "allProjects", "true", "reason", "Promote shared security rules globally"), csrf))
                .andExpect(status().isForbidden());
        assertThat(workRulesRead.findSet(code).allProjects()).isFalse();

        // Perform real WebAuthn passkey re-auth with TestPasskeys.OWNER -> toggle succeeds!
        performPasskeyReauth(owner, csrf);
        FlashMap toggleFlash = owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                "allProjects", "true", "reason", "Promote shared security rules globally"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code)).andReturn().getFlashMap();
        assertThat(toggleFlash.get("flashKey")).isEqualTo("rules.flash.allProjectsOn");
        assertThat(workRulesRead.findSet(code).allProjects()).isTrue();

        // Stage a draft on global set and try publishing WITHOUT re-auth (proof was single-use!) -> 403 REAUTH_REQUIRED
        owner.perform(owner.form("/rule-sets/" + code + "/drafts", Form.of(
                "action", "ADD", "operationKey", UUID.randomUUID().toString(),
                "title", "Global check rule", "level", "MUST", "phases", "GENERAL",
                "role", "ALL", "kindCode", "SECURITY", "sortOrder", "30", "body", "Applies to every project."), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=rules"));
        long globalDraftRev = workRulesRead.findSet(code).draftRev();
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(globalDraftRev),
                "reason", "Global publish without fresh re-auth must fail"), csrf))
                .andExpect(status().isForbidden());

        // Re-authenticate again with passkey -> global publish succeeds!
        performPasskeyReauth(owner, csrf);
        owner.perform(owner.form("/rule-sets/" + code + "/publish", Form.of(
                "expectedDraftRev", Long.toString(globalDraftRev),
                "reason", "Global publish after fresh passkey re-authentication"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code + "?tab=revisions"));

        // Clean up global set so it doesn't interfere with other tests in the shared schema: disable all_projects
        performPasskeyReauth(owner, csrf);
        owner.perform(owner.form("/rule-sets/" + code + "/all-projects", Form.of(
                "allProjects", "false", "reason", "Turn off global scope after test completes"), csrf))
                .andExpect(redirectedUrl("/rule-sets/" + code));
        assertThat(workRulesRead.findSet(code).allProjects()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7939")
    @Test
    @DisplayName("AC7 & AC8: rules_enforce=CHECK is refused while verification_required=N, and under CHECK the owner completes a task past an unchecked rule only with a reason: without one the task stays open, with one it completes with a warning and one audit record")
    void ac7And8_enforcementGuardAndOwnerCheckOverride() throws Exception {
        Seeded p = seeds.project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");

        // Turn verification_required OFF -> trying to set rules_enforce=CHECK via POST must fail
        projects.setVerificationRequired(p.project(), false, TestOwners.OWNER);
        long ver = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", p.project())
                .query(Long.class).single();
        owner.perform(owner.form("/projects/edit", Form.of(
                "id", p.project(), "displayName", p.project(), "title", "Updated title",
                "active", "true", "version", Long.toString(ver),
                "attr_names", "rules_enforce", "attr_rules_enforce", "CHECK"), csrf))
                .andExpect(status().isBadRequest());

        String projectsHtml = owner.perform(owner.get("/projects")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(projectsHtml).contains("data-verify-required=\"false\"",
                "data-min-hook=\"" + ProductVersion.current().major() + ".0.0\"",
                "CHECK mode requires verification records to be enabled");

        // Create task before turning CHECK on (so author does not need an ACK yet), then set verification_required=Y + CHECK
        String taskId = seeds.task(p, "Owner completion CHECK test");
        projects.setVerificationRequired(p.project(), true, TestOwners.OWNER);
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "QUALITY", null, null, null, 10, "Verify check gate",
                "Every completion must pass this rule."), TestOwners.OWNER);
        workRulePublish.publishAsOwner(projectSet.setCode(), "Publish CHECK rule for AC8", null, TestOwners.OWNER);
        long ver2 = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", p.project())
                .query(Long.class).single();
        owner.perform(owner.form("/projects/edit", Form.of(
                "id", p.project(), "displayName", p.project(), "title", "CHECK project",
                "active", "true", "version", Long.toString(ver2),
                "attr_names", "rules_enforce", "attr_rules_enforce", "CHECK"), csrf))
                .andExpect(redirectedUrl("/projects"));

        // The owner completes past an unchecked rule only with a reason, which the form asks for
        long taskVer = jdbc.sql("SELECT version FROM task WHERE id = :id").param("id", taskId)
                .query(Long.class).single();
        String taskHtml = owner.perform(owner.get("/tasks/detail").param("id", taskId)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(taskHtml).contains("id=\"status-rules-note\"", "Verify check gate", "name=\"rulesWaivedReason\"");

        var unexplained = Form.of(
                "id", taskId, "version", Long.toString(taskVer), "to", "COMPLETED",
                "reason", "Owner completing task despite unchecked MUST rule",
                "verificationWaivedReason", "Owner direct sign-off waiver",
                "operationKey", UUID.randomUUID().toString());
        String refusedHtml = owner.perform(owner.form("/tasks/status", unexplained, csrf)).andReturn().getResponse()
                .getContentAsString();
        assertThat(refusedHtml).contains("id=\"status-rules-refused\"", "Owner direct sign-off waiver");
        assertThat(jdbc.sql("SELECT state FROM task WHERE id = :id").param("id", taskId).query(String.class).single())
                .isNotEqualTo("COMPLETED");

        FlashMap statusFlash = owner.perform(owner.form("/tasks/status", Form.of(
                "id", taskId, "version", Long.toString(taskVer), "to", "COMPLETED",
                "reason", "Owner completing task despite unchecked MUST rule",
                "verificationWaivedReason", "Owner direct sign-off waiver",
                "rulesWaivedReason", "The rule does not hold for this work",
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(status().is3xxRedirection()).andReturn().getFlashMap();
        assertThat(statusFlash.get("flashKey")).isEqualTo("status.changed");
        assertThat(statusFlash.get("flashWarningKey")).isEqualTo("status.rulesUncheckedWarning");

        Integer overrideAudits = jdbc.sql(
                "SELECT COUNT(*) FROM owner_audit WHERE operation = 'RULE_GATE_OVERRIDE' AND subject = :id")
                .param("id", taskId).query(Integer.class).single();
        assertThat(overrideAudits).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7940")
    @Test
    @DisplayName("AC11: delegated publish badge, proposal decider, Owner decision/Stale proposal badges, and revert drafts confirmation count")
    void ac11_delegatedPublishRevisionsBadgesAndRevert() throws Exception {
        Seeded p = seeds.project();
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());
        String proposer = "codex:wr-del-p-" + SEQ.incrementAndGet();
        String publisher = "codex:wr-del-pub-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        grants.grant(new GrantCommand(publisher, p.project(), List.of("rule_publish"), null, null), TestOwners.OWNER);

        // Proposer submits rule -> delegated publisher decides & publishes -> rev 1 (delegated=1)
        var prop = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Delegated initial rule", "Body v1", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null,
                        null, "Initial delegated rule proposal"));
        workRuleWrites.decide(publisher,
                new RuleDecideCommand(UUID.randomUUID().toString(), p.project(), prop.proposalId(), "ACCEPT",
                        "Delegated reviewer accepting rule", 0L));
        long draftRev1 = workRulesRead.findProjectSet(p.project()).draftRev();
        workRuleWrites.publish(publisher,
                new RulesPublishCommand(UUID.randomUUID().toString(), p.project(), draftRev1,
                        "Delegated publish rev 1"));

        String rule1Id = projectSet.setCode() + "-R-0001";
        // Create a stale proposal (based on v1) AND advance rule1 to v2 so proposal becomes stale
        var staleProp = workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "CHANGE",
                        rule1Id, "Stale update title", "Stale update body", "MUST", List.of("GENERAL"), "ALL",
                        "PROCESS", null, null, null, "Proposing edit against v1"));
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(rule1Id, WorkRuleDraftAction.CHANGE,
                "MUST", List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "Delegated initial rule v2",
                "Body v2"), TestOwners.OWNER);
        workRulePublish.publishAsOwner(projectSet.setCode(), "Owner update creating rev 2", null, TestOwners.OWNER);

        // Also stage 2 pending drafts before revert so confirm text displays exact count "2"
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "DOCS", null, null, null, 20, "Pending draft A", "Body A"),
                TestOwners.OWNER);
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "DOCS", null, null, null, 30, "Pending draft B", "Body B"),
                TestOwners.OWNER);

        // Also create an external shared rule + proposal overriding it to verify "Owner decision" badge
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/rule-sets");
        String extCode = "EXT" + SEQ.incrementAndGet();
        owner.perform(owner.form("/rule-sets", Form.of("code", extCode, "name", "External Set"), csrf))
                .andExpect(redirectedUrl("/rule-sets"));
        workRuleDrafts.saveDraftAsOwner(extCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "External base rule", "Ext body"),
                TestOwners.OWNER);
        workRulePublish.publishAsOwner(extCode, "Publish external base rule", null, TestOwners.OWNER);
        owner.perform(owner.form("/projects/" + p.project() + "/rules/sets/link", Form.of("setCode", extCode,
                "operationKey", UUID.randomUUID().toString()), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=rules"));
        workRuleWrites.propose(proposer,
                new RuleProposeCommand(UUID.randomUUID().toString(), p.project(), projectSet.setCode(), "ADD", null,
                        "Override external rule", "Override body", "MUST", List.of("GENERAL"), "ALL", "PROCESS", null,
                        null, extCode + "-R-0001", "Overriding external shared rule"));

        String revHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=revisions"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(revHtml).contains("Delegated", publisher, "delete all 2 currently staged draft(s)");

        String propHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=proposals"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(propHtml).contains("Stale proposal", "Owner decision", publisher, staleProp.proposalId());

        String publishTabHtml = owner.perform(owner.get("/projects/" + p.project() + "/rules?tab=publish"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(publishTabHtml).contains("live delegated rule_publish grant");

        // Owner reverts drafts to rev 1 -> deletes 2 prior drafts, stages 1 CHANGE restoring rev 1
        owner.perform(owner.form("/projects/" + p.project() + "/rules/revert", Form.of("revNo", "1", "expectedDraftRev",
                Long.toString(workRulesRead.findSet(projectSet.setCode()).draftRev())), csrf))
                .andExpect(redirectedUrl("/projects/" + p.project() + "/rules?tab=publish"));
        assertThat(workRulesRead.draftsOfSet(projectSet.setCode())).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7941")
    @Test
    @DisplayName("Unauthenticated access refused, populated work-rules screens pass all 9 viewports with zero document and table-wrap overflow, the author preset leaves out verify/rule_publish/rule_propose, and OAuth consent supports scope presets and warnings")
    void ac9And12_authzNineViewportsAndSensitiveScopeWarnings() throws Exception {
        Seeded p = seeds.project();

        // AC9: unauthenticated browser redirected to /login
        Browser anon = new Browser(mvc);
        anon.perform(anon.get("/projects/" + p.project() + "/rules")).andExpect(status().is3xxRedirection());
        anon.perform(anon.get("/rule-sets")).andExpect(status().is3xxRedirection());

        // Populate real rows across all work-rules tabs and shared rule sets so adaptive tables are tested with data
        RuleSetView projectSet = workRulesRead.findProjectSet(p.project());
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("BEFORE_COMPLETE"), "ALL", "QUALITY", null, null, null, 10,
                "Verify adaptive table layout under populated rows",
                "Long rule body confirming responsive layout does not trigger horizontal table overflow."),
                TestOwners.OWNER);
        workRulePublish.publishAsOwner(projectSet.setCode(), "Publish initial rules for viewport test", null,
                TestOwners.OWNER);
        // Stage an unpublished draft so publish preview tab renders both draft table and affected-projects table
        workRuleDrafts.saveDraftAsOwner(projectSet.setCode(), new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "AUTHOR", "DOCS", null, null, null, 20,
                "Staged draft for publish preview table", "Staged body text for responsive check."),
                TestOwners.OWNER);
        // Record author acknowledgement + linked issue violation + decided proposal
        RulesSnapshot snap = workRulesRead.readRules(p.project(), null, null, true, null, "json", "en", null);
        workRuleWrites.ack(Seeds.AUTHOR, new RulesAckCommand(UUID.randomUUID().toString(), p.project(),
                snap.rulesRev(), snap.rulesSha256()));
        String issueId = seeds.issue(p, "Rule violation issue for responsive table check");
        String firstRuleId = projectSet.setCode() + "-R-0001";
        links.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_rule", issueId, firstRuleId,
                Seeds.REASON, false));
        String proposer = "codex:wr-vp-" + SEQ.incrementAndGet();
        grants.grant(new GrantCommand(proposer, p.project(), List.of("rule_propose"), null, null), TestOwners.OWNER);
        var prop = workRuleWrites.propose(proposer, new RuleProposeCommand(UUID.randomUUID().toString(), p.project(),
                projectSet.setCode(), "ADD", null, "Decided proposal row", "Proposal body text", "SHOULD",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, "Proposal for decided table"));
        workRuleDrafts.decideProposalAsOwner(prop.proposalId(), false, "Rejected for responsive table coverage", 0L,
                TestOwners.OWNER);
        // Create and publish a shared rule set so /rule-sets and /rule-sets/{code}?tab=revisions have populated tables
        String sharedCode = "VPSET" + SEQ.incrementAndGet();
        workRuleSets.addSharedSet(sharedCode, "Shared Viewport Rule Set", TestOwners.OWNER);
        workRuleDrafts.saveDraftAsOwner(sharedCode, new DraftInput(null, WorkRuleDraftAction.ADD, "MUST",
                List.of("GENERAL"), "ALL", "SECURITY", null, null, null, 10,
                "Shared viewport security rule", "Shared body confirming zero table overflow."), TestOwners.OWNER);
        workRulePublish.publishAsOwner(sharedCode, "Publish shared viewport set", null, TestOwners.OWNER);
        workRuleSets.linkSharedSet(p.project(), sharedCode, null, TestOwners.OWNER);

        Browser owner = Browser.signedIn(mvc);
        Map<String, String> populatedScreens = populatedRuleScreens(p.project(), sharedCode);

        for (Map.Entry<String, String> entry : populatedScreens.entrySet()) {
            String html = owner.perform(owner.get(entry.getValue()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            verifyNineViewportsPopulated(entry.getKey(), html);
        }

        // Grants page: the author preset leaves out verify, rule_publish, rule_propose; sensitive warnings work
        String grantsHtml = owner.perform(owner.get("/grants")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode grantsCheck = runInBrowser(grantsHtml, """
                const form = document.getElementById("add-project-form");
                const readBox = form.querySelector('input[name="scopes"][value="read"]');
                const issueBox = form.querySelector('input[name="scopes"][value="issue_create"]');
                const verifyBox = form.querySelector('input[name="scopes"][value="verify"]');
                const pubBox = form.querySelector('input[name="scopes"][value="rule_publish"]');
                const propBox = form.querySelector('input[name="scopes"][value="rule_propose"]');
                const pubChipSensitive = pubBox.closest(".scope-chip").hasAttribute("data-sensitive");
                const propChipSensitive = propBox.closest(".scope-chip").hasAttribute("data-sensitive");
                const pubWarn = form.querySelector("[data-rule-publish-warning]");
                const propWarn = form.querySelector("[data-rule-propose-warning]");

                // 1) Pre-check ALL scopes first, then click the author preset: verify, rule_publish,
                //    and rule_propose must ALL be unchecked while read and regular write scopes stay checked
                form.querySelector('[data-scope-preset="all"]').click();
                const preAllChecked = verifyBox.checked && pubBox.checked && propBox.checked;
                form.querySelector('[data-scope-preset="author"]').click();
                const stdRead = readBox.checked;
                const stdIssue = issueBox.checked;
                const stdVerify = verifyBox.checked;
                const stdPub = pubBox.checked;
                const stdProp = propBox.checked;
                const stdPubWarnHidden = pubWarn.hidden;
                const stdPropWarnHidden = propWarn.hidden;

                // 1b) The view preset checks ONLY read and clears all write/review scopes
                form.querySelector('[data-scope-preset="view"]').click();
                const roReadOnly = readBox.checked && !issueBox.checked && !verifyBox.checked
                  && !pubBox.checked && !propBox.checked
                  && form.querySelectorAll('input[name="scopes"]:checked').length === 1;

                // 2) Direct click on rule_publish & rule_propose shows warnings
                pubBox.click();
                const directPubWarnShown = !pubWarn.hidden && pubWarn.textContent.includes("Self-approval");
                propBox.click();
                const directPropWarnShown = !propWarn.hidden;

                // 3) Clear all hides warnings, Select all checks both and shows both warnings
                form.querySelector('[data-scope-preset="none"]').click();
                const noneHidden = pubWarn.hidden && propWarn.hidden;
                form.querySelector('[data-scope-preset="all"]').click();
                const allPubWarnShown = !pubWarn.hidden && pubBox.checked;
                const allPropWarnShown = !propWarn.hidden && propBox.checked;

                window.wrDone({ pubChipSensitive, propChipSensitive, preAllChecked, stdRead, stdIssue, stdVerify,
                  roReadOnly, stdPub, stdProp, stdPubWarnHidden, stdPropWarnHidden, directPubWarnShown,
                  directPropWarnShown, noneHidden, allPubWarnShown, allPropWarnShown });
                """);
        assertThat(grantsCheck.get("pubChipSensitive").asBoolean()).isTrue();
        assertThat(grantsCheck.get("propChipSensitive").asBoolean()).isTrue();
        assertThat(grantsCheck.get("preAllChecked").asBoolean()).isTrue();
        assertThat(grantsCheck.get("stdRead").asBoolean()).isTrue();
        assertThat(grantsCheck.get("stdIssue").asBoolean()).isTrue();
        assertThat(grantsCheck.get("stdVerify").asBoolean()).isFalse();
        assertThat(grantsCheck.get("roReadOnly").asBoolean()).isTrue();
        assertThat(grantsCheck.get("stdPub").asBoolean()).isFalse();
        assertThat(grantsCheck.get("stdProp").asBoolean()).isFalse();
        assertThat(grantsCheck.get("stdPubWarnHidden").asBoolean()).isTrue();
        assertThat(grantsCheck.get("stdPropWarnHidden").asBoolean()).isTrue();
        assertThat(grantsCheck.get("directPubWarnShown").asBoolean()).isTrue();
        assertThat(grantsCheck.get("directPropWarnShown").asBoolean()).isTrue();
        assertThat(grantsCheck.get("noneHidden").asBoolean()).isTrue();
        assertThat(grantsCheck.get("allPubWarnShown").asBoolean()).isTrue();
        assertThat(grantsCheck.get("allPropWarnShown").asBoolean()).isTrue();

        // OAuth consent screen: sensitive chip classes + scope presets (all, author, view, none) + warnings
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest("WorkRule OAuth Client",
                List.of(CALLBACK_URI), List.of("authorization_code", "refresh_token"), List.of("code"), "none"),
                Integer.MAX_VALUE);
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        String clientId = ((DcrOutcome.Registered) outcome).client().client().clientId();
        String consentUri = UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", CALLBACK_URI)
                .queryParam("response_type", "code")
                .queryParam("state", "s1")
                .queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", RESOURCE_URI)
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();
        String consentHtml = owner.perform(owner.get(consentUri)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode oauthCheck = runInBrowser(consentHtml, """
                const form = document.getElementById("oauth-consent-form");
                const group = form.querySelector("details.oauth-project-scopes");
                group.open = true;
                const box = (token) => group.querySelector('input[name="projectScopes"][value$=":' + token + '"]');
                const allBoxes = () => [...group.querySelectorAll('input[name="projectScopes"]')];
                const checkedTokens = () => allBoxes().filter((b) => b.checked).map((b) => b.value.split(":").pop());
                const chosenEl = group.querySelector("[data-oauth-chosen]");
                const pubBox = box("rule_publish");
                const propBox = box("rule_propose");
                const pubSensitive = pubBox.closest(".scope-chip").hasAttribute("data-sensitive");
                const propSensitive = propBox.closest(".scope-chip").hasAttribute("data-sensitive");
                const pubWarn = form.querySelector("[data-rule-publish-warning]");
                const propWarn = form.querySelector("[data-rule-propose-warning]");
                const initialHidden = pubWarn.hidden && propWarn.hidden;

                // Select all preset checks every scope and shows sensitive warnings
                group.querySelector('[data-scope-preset="all"]').click();
                const allCount = checkedTokens().length;
                const totalCount = allBoxes().length;
                const allWarningsShown = !pubWarn.hidden && !propWarn.hidden;
                const chosenAll = chosenEl.textContent.trim();

                // The author preset unchecks verify, rule_publish, rule_propose while keeping read & issue_create
                group.querySelector('[data-scope-preset="author"]').click();
                const stdTokens = checkedTokens();
                const stdExcludedClear = !box("verify").checked
                  && !pubBox.checked && !propBox.checked;
                const stdRegularChecked = box("read").checked && box("issue_create").checked;
                const stdWarningsHidden = pubWarn.hidden && propWarn.hidden;
                const chosenStd = chosenEl.textContent.trim();

                // The view preset checks ONLY read
                group.querySelector('[data-scope-preset="view"]').click();
                const roTokens = checkedTokens();
                const chosenRo = chosenEl.textContent.trim();

                // Clear all preset unchecks everything
                group.querySelector('[data-scope-preset="none"]').click();
                const noneCount = checkedTokens().length;
                const chosenNone = chosenEl.textContent.trim();

                // Direct clicks on rule_publish and rule_propose re-show warnings
                pubBox.click();
                propBox.click();
                const shownAfterClick = !pubWarn.hidden && !propWarn.hidden;

                window.wrDone({
                  pubSensitive, propSensitive, initialHidden, allCount, totalCount, allWarningsShown, chosenAll,
                  stdCount: stdTokens.length, stdExcludedClear, stdRegularChecked, stdWarningsHidden, chosenStd,
                  roTokens, chosenRo, noneCount, chosenNone, shownAfterClick
                });
                """);
        int totalScopes = oauthCheck.get("totalCount").asInt();
        assertThat(oauthCheck.get("pubSensitive").asBoolean()).isTrue();
        assertThat(oauthCheck.get("propSensitive").asBoolean()).isTrue();
        assertThat(oauthCheck.get("initialHidden").asBoolean()).isTrue();
        assertThat(oauthCheck.get("allCount").asInt()).isEqualTo(totalScopes);
        assertThat(oauthCheck.get("allWarningsShown").asBoolean()).isTrue();
        assertThat(oauthCheck.get("chosenAll").asString()).contains(totalScopes + " of " + totalScopes);
        assertThat(oauthCheck.get("stdCount").asInt()).isEqualTo(totalScopes - 3);
        assertThat(oauthCheck.get("stdExcludedClear").asBoolean()).isTrue();
        assertThat(oauthCheck.get("stdRegularChecked").asBoolean()).isTrue();
        assertThat(oauthCheck.get("stdWarningsHidden").asBoolean()).isTrue();
        assertThat(oauthCheck.get("chosenStd").asString()).contains((totalScopes - 3) + " of " + totalScopes);
        assertThat(oauthCheck.get("roTokens").size()).isEqualTo(1);
        assertThat(oauthCheck.get("roTokens").get(0).asString()).isEqualTo("read");
        assertThat(oauthCheck.get("chosenRo").asString()).contains("1 of " + totalScopes);
        assertThat(oauthCheck.get("noneCount").asInt()).isZero();
        assertThat(oauthCheck.get("chosenNone").asString()).contains("0 of " + totalScopes);
        assertThat(oauthCheck.get("shownAfterClick").asBoolean()).isTrue();
    }

    private void verifyNineViewportsPopulated(String routeLabel, String html) throws Exception {
        Files.writeString(work.resolve("measure.js"), """
                "use strict";
                window.addEventListener("message", (event) => {
                  let req;
                  try { req = typeof event.data === "string" ? JSON.parse(event.data) : event.data; } catch (e) { return; }
                  if (!req || req.type !== "measure") { return; }
                  window.setTimeout(() => {
                    try {
                      void document.documentElement.offsetWidth;
                      const failures = [];
                      const docOverflow = document.documentElement.scrollWidth - window.innerWidth;
                      if (docOverflow > 1) {
                        failures.push(req.w + "x" + req.h + " doc-overflow=" + docOverflow);
                      }
                      const rows = document.querySelectorAll("tbody tr").length;
                      for (const wrap of document.querySelectorAll(".table-wrap:not(.table-wrap--matrix)")) {
                        const style = window.getComputedStyle(wrap);
                        if (style.display === "none" || style.visibility === "hidden") { continue; }
                        if (wrap.clientWidth > 0 && wrap.scrollWidth > wrap.clientWidth + 1) {
                          failures.push(req.w + "x" + req.h + " table-wrap-overflow=" + (wrap.scrollWidth - wrap.clientWidth));
                        }
                      }
                      window.parent.postMessage(JSON.stringify({ type: "measured", failures, rows }), "*");
                    } catch (err) {
                      window.parent.postMessage(JSON.stringify({ type: "error", message: String(err) }), "*");
                    }
                  }, 15);
                });
                window.addEventListener("load", () => {
                  window.parent.postMessage(JSON.stringify({ type: "ready" }), "*");
                });
                """);
        String page = StaticAssets.relative(html)
                .replace("</body>", "<script src=\"measure.js\" defer></script></body>");
        Files.writeString(work.resolve("page.html"), page);
        Files.writeString(work.resolve("outer.js"), """
                "use strict";
                const viewports = [
                  [360, 780], [390, 844], [412, 915], [768, 1024], [820, 1180],
                  [1024, 768], [1280, 800], [1440, 900], [1920, 1080]
                ];
                const allFailures = [];
                let maxRows = 0;
                let idx = 0;
                function finish(payload) {
                  const pre = document.createElement("pre");
                  pre.id = "wr-results";
                  pre.textContent = JSON.stringify(payload);
                  document.body.appendChild(pre);
                }
                function nextViewport() {
                  const frame = document.getElementById("screen");
                  if (idx >= viewports.length) {
                    finish({ failures: allFailures, maxRows });
                    return;
                  }
                  const [w, h] = viewports[idx++];
                  frame.style.width = w + "px";
                  frame.style.height = h + "px";
                  window.setTimeout(() => {
                    frame.contentWindow.postMessage(JSON.stringify({ type: "measure", w, h }), "*");
                  }, 15);
                }
                window.addEventListener("message", (event) => {
                  let msg;
                  try { msg = typeof event.data === "string" ? JSON.parse(event.data) : event.data; } catch (e) { return; }
                  if (msg.type === "ready") {
                    nextViewport();
                  } else if (msg.type === "measured") {
                    for (const f of msg.failures) { allFailures.push(f); }
                    if (msg.rows > maxRows) { maxRows = msg.rows; }
                    nextViewport();
                  } else if (msg.type === "error") {
                    allFailures.push("measure-error: " + msg.message);
                    finish({ failures: allFailures, maxRows });
                  }
                });
                """);
        Path outer = work.resolve("outer.html");
        Files.writeString(outer, """
                <!DOCTYPE html><html><head><meta charset="utf-8"><script src="outer.js"></script></head><body style="margin:0">
                <iframe id="screen" src="page.html" style="border:0;width:360px;height:780px"></iframe>
                </body></html>
                """);
        String json = browser.dumpDom(outer.toUri().toString(), 1960, 1220, 5000).results(RESULTS, routeLabel);
        JsonNode parsed = JSON.readTree(json);
        assertThat(parsed.get("failures")).as("%s 9-viewport doc & table-wrap overflow", routeLabel).isEmpty();
        if (!"project-rules".equals(routeLabel)) {
            assertThat(parsed.get("maxRows").asInt()).as("%s seeded table rows present", routeLabel).isPositive();
        }
    }

    /** Re-authenticates {@code browser} with the passkey of the owner. */
    private void performPasskeyReauth(Browser browser, String csrf) throws Exception {
        MvcResult options = browser.perform(PasskeyCeremonies.post(browser, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk()).andReturn();
        String challenge = JsonPath.read(options.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion assertion = TestPasskeys.OWNER.assertion(challenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        browser.perform(PasskeyCeremonies.post(browser, "/reauth/passkey/verify", csrf,
                PasskeyCeremonies.loginBody(assertion)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));
    }

    /** The screens of the work rules of {@code project} and of the shared set {@code sharedCode}, by label. */
    private static Map<String, String> populatedRuleScreens(String project, String sharedCode) {
        Map<String, String> screens = new java.util.LinkedHashMap<>();
        screens.put("project-rules", "/projects/" + project + "/rules?tab=rules");
        screens.put("project-rules-publish", "/projects/" + project + "/rules?tab=publish");
        screens.put("project-rules-revisions", "/projects/" + project + "/rules?tab=revisions");
        screens.put("project-rules-proposals", "/projects/" + project + "/rules?tab=proposals");
        screens.put("project-rules-acks", "/projects/" + project + "/rules?tab=acknowledgements");
        screens.put("project-rules-violations", "/projects/" + project + "/rules?tab=violations");
        screens.put("rule-sets", "/rule-sets");
        screens.put("rule-set-revisions", "/rule-sets/" + sharedCode + "?tab=revisions");
        return screens;
    }

    /** The size of the frame that shows the page under test. */
    private static final int FRAME_WIDTH = 1280;
    private static final int FRAME_HEIGHT = 800;

    private JsonNode runInBrowser(String html, String scenario) throws Exception {
        Files.writeString(work.resolve("before.js"), """
                "use strict";
                window.__wrErrors = [];
                window.addEventListener("error", (e) => window.__wrErrors.push(String(e.message)));
                window.wrDone = (data) => {
                  window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.__wrErrors }, data)), "*");
                };
                """);
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\n(async () => {\n" + scenario + """
                })().catch((err) => window.wrDone({ scenarioError: String((err && err.stack) || err) }));
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(work.resolve("page.html"), page);
        Files.writeString(work.resolve("outer.js"), """
                "use strict";
                window.addEventListener("message", (event) => {
                  const pre = document.createElement("pre");
                  pre.id = "wr-results";
                  pre.textContent = event.data;
                  document.body.appendChild(pre);
                });
                """);
        Path outer = work.resolve("outer.html");
        Files.writeString(outer, """
                <!DOCTYPE html><html><head><meta charset="utf-8"><script src="outer.js"></script></head><body style="margin:0">
                <iframe id="screen" src="page.html" style="border:0;width:%dpx;height:%dpx"></iframe>
                </body></html>
                """.formatted(FRAME_WIDTH, FRAME_HEIGHT));
        String json = browser.dumpDom(outer.toUri().toString(), Math.max(1400, FRAME_WIDTH + 40),
                Math.max(1000, FRAME_HEIGHT + 40), 5000).results(RESULTS, "the scenario");
        JsonNode parsed = JSON.readTree(json);
        assertThat(parsed.path("scenarioError").isMissingNode()).as("scenario error: %s", parsed.path("scenarioError"))
                .isTrue();
        assertThat(parsed.get("pageErrors")).isEmpty();
        return parsed;
    }
}
