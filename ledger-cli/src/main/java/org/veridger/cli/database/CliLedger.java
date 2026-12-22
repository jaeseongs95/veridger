// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import java.util.function.Supplier;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CriterionVersionLinkService;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.application.write.TestCaseMigration;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.dao.DataAccessException;

/**
 * The door of the owner commands to the ledger: the application services the admin web uses, the actor of the audit trail
 * and the door that turns a refusal of the ledger into the CLI's refusal ({@link LedgerRefusals}). It exists only when a
 * usable JDBC driver is registered (see {@link CliLedgerConfiguration}, which imports it as a component under its
 * condition), so a command that asks for it and finds none reports DRIVER_NOT_CONFIGURED.
 */
public final class CliLedger {

    private final ProjectService projects;
    private final CommonCodeService codes;
    private final ProjectAttributeService attributes;
    private final GrantService grants;
    private final PasskeyService passkeys;
    private final HostKeyService hostKeys;
    private final OAuthAdminService oauth;
    private final OAuthKeyAdminService oauthKeys;
    private final OAuthSettingService oauthSettings;
    private final CriterionVersionLinkService criterionVersionLinks;
    private final WorkRuleReadService workRuleRead;
    private final WorkRuleSetService workRuleSets;
    private final WorkRuleDraftService workRuleDrafts;
    private final WorkRulePublishService workRulePublish;
    private final TestCaseMigration testCaseMigration;
    private final CliActor actor;
    private final SchemaReadiness readiness;
    private final LedgerRefusals refusals;

    public CliLedger(ProjectService projects, CommonCodeService codes, ProjectAttributeService attributes,
            GrantService grants, PasskeyService passkeys,
            HostKeyService hostKeys, OAuthAdminService oauth, OAuthKeyAdminService oauthKeys,
            OAuthSettingService oauthSettings,
            CriterionVersionLinkService criterionVersionLinks, WorkRuleReadService workRuleRead,
            WorkRuleSetService workRuleSets, WorkRuleDraftService workRuleDrafts,
            WorkRulePublishService workRulePublish, TestCaseMigration testCaseMigration, CliActor actor,
            SchemaReadiness readiness, LedgerRefusals refusals) {
        this.projects = projects;
        this.codes = codes;
        this.attributes = attributes;
        this.grants = grants;
        this.passkeys = passkeys;
        this.hostKeys = hostKeys;
        this.oauth = oauth;
        this.oauthKeys = oauthKeys;
        this.oauthSettings = oauthSettings;
        this.criterionVersionLinks = criterionVersionLinks;
        this.workRuleRead = workRuleRead;
        this.workRuleSets = workRuleSets;
        this.workRuleDrafts = workRuleDrafts;
        this.workRulePublish = workRulePublish;
        this.testCaseMigration = testCaseMigration;
        this.actor = actor;
        this.readiness = readiness;
        this.refusals = refusals;
    }

    public ProjectService projects() {
        return projects;
    }

    public CommonCodeService codes() {
        return codes;
    }

    /** The attributes of the projects ({@code project-attr-set}). */
    public ProjectAttributeService attributes() {
        return attributes;
    }

    public GrantService grants() {
        return grants;
    }

    /** The passkeys of the owner ({@code passkey-code}). */
    public PasskeyService passkeys() {
        return passkeys;
    }

    /** The public keys of the client PCs that sign the author attestation ({@code host-key-register}, {@code host-key-revoke}). */
    public HostKeyService hostKeys() {
        return hostKeys;
    }

    /** OAuth 2.1 clients and token families ({@code oauth-client-add}, {@code oauth-client-list}, {@code oauth-client-revoke}, {@code oauth-grant-revoke}). */
    public OAuthAdminService oauth() {
        return oauth;
    }

    /** The OAuth 2.1 signing keys ({@code oauth-key-retire}, {@code oauth-key-rotate}). */
    public OAuthKeyAdminService oauthKeys() {
        return oauthKeys;
    }

    /** Runtime OAuth operational settings ({@code oauth-setting}). */
    public OAuthSettingService oauthSettings() {
        return oauthSettings;
    }

    /**
     * The 12.x links of release criteria to other versions: their sources, the read-only archive and the record of the links
     * given up ({@code criterion-version-links}).
     */
    public CriterionVersionLinkService criterionVersionLinks() {
        return criterionVersionLinks;
    }

    /** Work-rule read and Markdown rendering ({@code rules-export}, {@code rule-set list}). */
    public WorkRuleReadService workRuleRead() {
        return workRuleRead;
    }

    /** Shared work-rule set administration ({@code rule-set}). */
    public WorkRuleSetService workRuleSets() {
        return workRuleSets;
    }

    /** Work-rule draft authoring and Markdown import ({@code rules-import}). */
    public WorkRuleDraftService workRuleDrafts() {
        return workRuleDrafts;
    }

    /** Owner work-rule publishing and dry-run preview ({@code rules-publish}). */
    public WorkRulePublishService workRulePublish() {
        return workRulePublish;
    }

    /** The move of a project from test names to case numbers ({@code tests-migrate export}, {@code tests-migrate renumber}). */
    public TestCaseMigration testCaseMigration() {
        return testCaseMigration;
    }

    /** The audit actor {@code cli:<process user>}. */
    public OwnerIdentity actor() {
        return actor.current();
    }

    /**
     * Runs the work on the ledger after the schema was checked. A business refusal of the ledger is the CLI refusal
     * LEDGER_REFUSED (its code and, for a validation failure, the first field and reason; never an input value); a database
     * failure is DATABASE_FAILED (the cause is in the log).
     */
    public <T> T call(Supplier<T> work) {
        return call(LedgerRefusals.Context.GENERIC, work);
    }

    /** As {@link #call(Supplier)}, with a refusal of the ledger translated for what the owner was doing ({@code context}). */
    public <T> T call(LedgerRefusals.Context context, Supplier<T> work) {
        readiness.require();
        try {
            return work.get();
        } catch (LedgerException refused) {
            throw refusals.translate(refused, context);
        } catch (DataAccessException failure) {
            throw new FailureException(ErrorCode.DATABASE_FAILED, failure);
        }
    }
}
