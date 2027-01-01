// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.ActiveSessionView;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.TestApplication;
import org.veridger.apptest.LedgerTestInfrastructure;
import org.veridger.apptest.LedgerTestInfrastructure.SchemaMigrated;
import org.veridger.apptest.LedgerTestSettings;
import org.veridger.apptest.SignInChangeV34Families;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.testplatform.database.StoredRows;

/**
 * FUP-09: an installation upgraded from V34 whose live admin session families were signed in under an earlier sign-in. The
 * schema is built up to V34 by the shipped files and given the families of that time; the application then migrates it to
 * the latest version as it starts, and the revocation that the admin web runs when it starts revokes the families that the
 * configured sign-in no longer admits.
 */
@VeridgerKind("INT")
@ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
class SignInChangeUpgradeTest {

    private static final SignInBinding CONFIGURED = SignInChangeV34Families.CONFIGURED;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8718")
    @Test
    @DisplayName("FUP-09: a V34 database with live families of an earlier admin token, of OpenID Connect and of a passkey and one of the configured token migrates to the latest version; the revocation of the start then revokes the three as SIGN_IN_CHANGED with exactly one audit row, keeps the family of the configured token and the revoked one as they were, and a second start revokes nothing and writes no row")
    void fup09_aV34DatabaseWithFamiliesOfAnEarlierSignInIsSweptOnceAfterTheUpgrade() {
        new ApplicationContextRunner()
                .withUserConfiguration(TestApplication.class, LedgerTestInfrastructure.class,
                        SignInChangeV34Families.class)
                .withPropertyValues(LedgerTestSettings.QUIET_BANNER, LedgerTestSettings.QUIET_LOG, LedgerTestSettings.NO_JMX)
                .withInitializer(new ClonedDatabaseInitializer())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LedgerAppContext ctx = new LedgerAppContext(context);
                    assertThat(context.getBean(SchemaMigrated.class).versions()).as("the versions the start applied")
                            .isNotEmpty().allSatisfy(version -> assertThat(version).isGreaterThan(34));
                    JdbcClient jdbc = ctx.jdbc();
                    AdminSessionService sessions = ctx.bean(AdminSessionService.class);
                    assertThat(sessions.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                            .containsExactlyInAnyOrder("f-current", "f-earlier", "f-oidc", "f-passkey");

                    long auditRows = jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();

                    assertThat(sessions.revokeFamiliesOfOtherSignIns(CONFIGURED)).isEqualTo(3);

                    assertThat(jdbc.sql("SELECT family_id || ':' || COALESCE(revocation_reason, '-') || ':' "
                            + "|| COALESCE(revoked_by, '-') FROM admin_session_family ORDER BY family_id")
                            .query(String.class).list()).containsExactly("f-current:-:-",
                                    "f-earlier:SIGN_IN_CHANGED:system", "f-oidc:SIGN_IN_CHANGED:system",
                                    "f-passkey:SIGN_IN_CHANGED:system", "f-revoked:LOGOUT:self");
                    assertThat(sessions.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                            .containsExactly("f-current");
                    assertThat(jdbc.sql("SELECT actor || '|' || operation || '|' || subject || '|' || detail "
                            + "FROM owner_audit WHERE operation = 'SIGN_IN_CHANGED' ORDER BY id").query(String.class).list())
                            .containsExactly("system|SIGN_IN_CHANGED|admin-session|revoked=3");
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                            .as("exactly one audit row").isEqualTo(auditRows + 1);

                    assertThat(sessions.revokeFamiliesOfOtherSignIns(CONFIGURED)).as("a second start").isZero();
                    assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single())
                            .isEqualTo(auditRows + 1);
                });
    }
}
