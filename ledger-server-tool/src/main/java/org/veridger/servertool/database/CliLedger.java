// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import java.util.function.Supplier;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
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
import org.veridger.commandline.FailureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.servertool.ServerErrorCode;

/**
 * The door of the owner commands to the ledger: the application services the admin web uses, the actor of the audit trail
 * and the door that turns a refusal of the ledger into the CLI's refusal ({@link LedgerRefusals}). It exists only when a
 * usable JDBC driver is registered (see {@link CliLedgerConfiguration}, which imports it as a component under its
 * condition), so a command that asks for it and finds none reports DRIVER_NOT_CONFIGURED.
 */
@RequiredArgsConstructor
public final class CliLedger {

    @Getter
    private final ProjectService projects;
    @Getter
    private final CommonCodeService codes;
    /** The attributes of the projects ({@code project-attr-set}). */
    @Getter
    private final ProjectAttributeService attributes;
    @Getter
    private final GrantService grants;
    /** The passkeys of the owner ({@code passkey-code}). */
    @Getter
    private final PasskeyService passkeys;
    /**
     * The public keys of the client PCs that sign the author attestation ({@code host-key-register}, {@code host-key-revoke}).
     */
    @Getter
    private final HostKeyService hostKeys;
    /**
     * OAuth 2.1 clients and token families ({@code oauth-client-add}, {@code oauth-client-list}, {@code oauth-client-revoke},
     * {@code oauth-grant-revoke}).
     */
    @Getter
    private final OAuthAdminService oauth;
    /** The OAuth 2.1 signing keys ({@code oauth-key-retire}, {@code oauth-key-rotate}). */
    @Getter
    private final OAuthKeyAdminService oauthKeys;
    /** Runtime OAuth operational settings ({@code oauth-setting}). */
    @Getter
    private final OAuthSettingService oauthSettings;
    /**
     * The 12.x links of release criteria to other versions: their sources, the read-only archive and the record of the links
     * given up ({@code criterion-version-links}).
     */
    @Getter
    private final CriterionVersionLinkService criterionVersionLinks;
    /** Work-rule read and Markdown rendering ({@code rules-export}, {@code rule-set list}). */
    @Getter
    private final WorkRuleReadService workRuleRead;
    /** Shared work-rule set administration ({@code rule-set}). */
    @Getter
    private final WorkRuleSetService workRuleSets;
    /** Work-rule draft authoring and Markdown import ({@code rules-import}). */
    @Getter
    private final WorkRuleDraftService workRuleDrafts;
    /** Owner work-rule publishing and dry-run preview ({@code rules-publish}). */
    @Getter
    private final WorkRulePublishService workRulePublish;
    /** The move of a project from test names to case numbers ({@code tests-migrate export}, {@code tests-migrate renumber}). */
    @Getter
    private final TestCaseMigration testCaseMigration;
    private final CliActor actor;
    private final SchemaReadiness readiness;
    private final LedgerRefusals refusals;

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
            throw new FailureException(ServerErrorCode.DATABASE_FAILED, failure);
        }
    }
}
