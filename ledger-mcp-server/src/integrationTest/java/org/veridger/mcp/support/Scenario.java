// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.veridger.database.repository.VerificationRepository;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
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
    private final String projectId;
    private final String code;

    public Scenario(ApplicationContext context) {
        this.context = context;
        int number = context.getBean(ProjectNumbers.class).next();
        this.projectId = "p" + number;
        this.code = "E2E" + number;
        context.getBean(ProjectService.class).add(new ProjectCommand(projectId, code, "Project " + number),
                TestOwners.OWNER);
        // the tests of other features complete items without verification records; the ones of the rule turn it on again
        context.getBean(VerificationRepository.class).setVerifyRequired(projectId, false);
        grant(AUTHOR, "read", "issue", "spec", "task", "deliverable", "verify",
                "test_sync", "test_upload", "test_scope");
        grant(REVIEWER, "read", "deliverable", "verify");
        grant(RULE_PROPOSER, "read", "rule_propose");
        grant(RULE_PUBLISHER, "read", "rule_publish");
        grant(ISSUE_ONLY, "read", "issue");
    }

    /** Turns on the rule that completions need a passing verification record (the default of a new project). */
    public void requireVerification() {
        context.getBean(VerificationRepository.class).setVerifyRequired(projectId, true);
    }

    public void grant(String author, String... scopes) {
        context.getBean(GrantService.class).grant(new GrantCommand(author, projectId, GrantSets.tokens(scopes), null, null),
                TestOwners.OWNER);
    }

    public String actorWith(String label, String... scopes) {
        String actor = "claude:" + label + "-" + projectId;
        grant(actor, scopes);
        return actor;
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    public Scenario anotherProject() {
        return new Scenario(context);
    }

    public String projectId() {
        return projectId;
    }

    public String code() {
        return code;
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
