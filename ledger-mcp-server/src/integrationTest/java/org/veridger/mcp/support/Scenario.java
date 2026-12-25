// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.function.Function;
import lombok.Getter;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;
import org.springframework.context.ApplicationContext;

/**
 * Isolated project fixture with standard test actors and 2.0 scopes ({@code issue}, {@code spec}, {@code task},
 * {@code deliverable}, {@code verify}).
 */
public final class Scenario {

    public static final String AUTHOR = "claude:e2e-author";
    public static final String REVIEWER = "codex:e2e-reviewer";
    public static final String RULE_PROPOSER = "claude:e2e-rule-proposer";
    public static final String RULE_PUBLISHER = "codex:e2e-rule-publisher";
    public static final String ISSUE_ONLY = "codex:issue-only";
    public static final String NOGRANT = "gemini:e2e-nogrant";
    public static final String REASON = "a reason that is long enough";
    public static final String EVIDENCE = "https://evidence.example/1";

    private final ApplicationContext context;
    @Getter
    private final String projectId;
    @Getter
    private final String code;
    /** The authors that hold the grants of the scenario. */
    @Getter
    private final Actors actors;

    /** A project whose grants the authors of the constants hold, as on every other project. */
    public Scenario(ApplicationContext context) {
        this(context, _ -> Actors.COMMON);
        grant(ISSUE_ONLY, "read", "issue");
    }

    /**
     * A project with authors of its own: whatever they wrote, this scenario wrote ({@link Actors}). {@link #AUTHOR}, whom the reads
     * that name no author are signed for, can read it.
     */
    public static Scenario withOwnActors(ApplicationContext context) {
        Scenario scenario = new Scenario(context, Actors::of);
        scenario.grant(AUTHOR, "read");
        return scenario;
    }

    private Scenario(ApplicationContext context, Function<String, Actors> actorsOf) {
        this.context = context;
        int number = context.getBean(ProjectNumbers.class).next();
        this.projectId = "p" + number;
        this.code = "E2E" + number;
        this.actors = actorsOf.apply(projectId);
        context.getBean(ProjectService.class).add(new ProjectCommand(projectId, code, "Project " + number),
                TestOwners.OWNER);
        // the tests of other features complete items without verification records; the ones of the rule turn it on again
        context.getBean(TestSql.class).inTransaction(
                () -> context.getBean(VerificationRepository.class).setVerifyRequired(projectId, false));
        grant(actors.author(), "read", "issue", "spec", "task", "deliverable", "verify",
                "test_sync", "test_upload", "test_scope");
        grant(actors.reviewer(), "read", "deliverable", "verify");
        grant(actors.ruleProposer(), "read", "rule_propose");
        grant(actors.rulePublisher(), "read", "rule_publish");
    }

    /** Turns on the rule that completions need a passing verification record (the default of a new project). */
    public void requireVerification() {
        context.getBean(TestSql.class).inTransaction(
                () -> context.getBean(VerificationRepository.class).setVerifyRequired(projectId, true));
    }

    public void grant(String author, String... scopes) {
        context.getBean(GrantTurns.class).run(author, () -> context.getBean(GrantService.class)
                .grant(new GrantCommand(author, projectId, GrantSets.tokens(scopes), null, null), TestOwners.OWNER));
    }

    public String actorWith(String label, String... scopes) {
        String actor = "claude:" + label + "-" + projectId;
        grant(actor, scopes);
        return actor;
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    /** The revision of the drafts of a set that its page sends when it is opened now. */
    public long shownDraftRev(String setCode) {
        return bean(WorkRuleReadService.class).findSet(setCode).draftRev();
    }

    /** Saves a draft of a set as the owner whose page shows the drafts as they are now. */
    public DraftItemView stageDraft(String setCode, DraftInput input) {
        return bean(WorkRuleDraftService.class).saveDraftAsOwner(setCode, input, shownDraftRev(setCode), TestOwners.OWNER);
    }

    /** Discards a draft of a set as the owner whose page shows the drafts as they are now. */
    public void discardDraft(String setCode, String ruleId) {
        bean(WorkRuleDraftService.class).deleteDraftAsOwner(setCode, ruleId, shownDraftRev(setCode), TestOwners.OWNER);
    }

    public Scenario anotherProject() {
        return new Scenario(context);
    }

    public String issueId(int number) {
        return code + "-I-" + String.format("%04d", number);
    }

    public String specId(int number) {
        return code + "-S-" + String.format("%04d", number);
    }

    public String taskId(int number) {
        return code + "-T-" + String.format("%04d", number);
    }

    public String criterionId(String suffix) {
        return code + "-C-" + suffix;
    }
}
