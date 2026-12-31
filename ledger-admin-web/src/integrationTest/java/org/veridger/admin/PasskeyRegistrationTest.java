// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.veridger.admin.support.PasskeyCeremonies.loginBody;
import static org.veridger.admin.support.PasskeyCeremonies.post;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.PasskeyCeremonies;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.application.admin.PasskeyService;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.PasskeyUser;
import org.veridger.testing.SoftwarePasskey;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/**
 * The registration of the one passkey of the owner (PSK-ENR-04, PSK-ENR-06 to PSK-ENR-09, SEC-AW-01), in a context whose
 * database has no live passkey to begin with ({@link AdminTestInfrastructure#OWNER_PASSKEY_PROPERTY} is {@code false}): only one
 * passkey may be live, so these tests cannot run where {@link TestPasskeys#OWNER} is registered. Every test starts from the reset
 * of the owner's shell ({@code passkey-code --remove-existing}, whose code opens the enrolment session).
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = AdminTestInfrastructure.OWNER_PASSKEY_PROPERTY + "=false")
@RequiredArgsConstructor
class PasskeyRegistrationTest {

    private final MockMvc mvc;

    private final TestSql jdbc;

    private final PasskeyService passkeys;

    private final PasskeyRepository repository;

    private final EnrolmentCodes enrolmentCodes;

    private static String unique() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static MultiValueMap<String, String> project(String id) {
        return Form.of("id", id, "code", id.toUpperCase(java.util.Locale.ROOT), "title", "t");
    }

    /** What the tests count before and after. */
    private enum Counted {
        PASSKEYS, PASSKEY_COUNTERS, OWNER_AUDIT
    }

    private int count(Counted counted) {
        return jdbc.sql(switch (counted) {
            case PASSKEYS -> "SELECT COUNT(*) FROM owner_passkey";
            case PASSKEY_COUNTERS -> "SELECT COUNT(*) FROM owner_passkey_counter";
            case OWNER_AUDIT -> "SELECT COUNT(*) FROM owner_audit";
        }).query(Integer.class).single();
    }

    /** The reset of the owner's shell and the sign-in with its code: an enrolment session with no live passkey. */
    private Browser enrol() throws Exception {
        Browser browser = new Browser(mvc);
        browser.signInWithCode(passkeys.issueCode(TestOwners.OWNER, true).code()).andExpect(status().is3xxRedirection());
        return browser;
    }

    /** A second enrolment session, with a code that was issued while no passkey was live (and so is still open). */
    private Browser anotherEnrolment() throws Exception {
        Browser browser = new Browser(mvc);
        browser.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection());
        return browser;
    }

    /** A passkey row as an installation from before the one-passkey rule has it: live, without the registration. */
    private void legacy(SoftwarePasskey key, String label) {
        PasskeyUser owner = passkeys.owner().orElseGet(() -> {
            passkeys.saveOwner(new PasskeyUser(TestPasskeys.USER_ID, "owner", "Owner"));
            return passkeys.owner().orElseThrow();
        });
        jdbc.inTransaction(() -> repository.insert(new OwnerPasskey(key.credentialId(), owner.userId(), key.publicKey(), 0, 1, 0, 0, "",
                key.attestationObject(TestPasskeys.RP_ID), label, PasskeyService.fingerprint(key.publicKey()), "legacy",
                Instant.now())));
    }

    private void assertRefused(Browser enrolling, String path, @Nullable String body, String language) throws Exception {
        String csrf = enrolling.csrfOf("/passkeys");
        enrolling.perform(post(enrolling, path, csrf, body).header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PASSKEY_ALREADY_REGISTERED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7824")
    @Test
    @DisplayName("PSK-ENR-04: with no live passkey the session of a one-time code registers one (label, audit row by code:enroll), the "
            + "passkey signs in a browser that writes directly, and the only passkey cannot be closed (409 PASSKEY_LAST_KEY)")
    void enr04_registerSignInAndTheOnlyOneIsKept() throws Exception {
        Browser enrolling = enrol();
        SoftwarePasskey added = new SoftwarePasskey();

        PasskeyCeremonies.register(enrolling, added, "laptop");

        assertThat(passkeys.live()).extracting(OwnerPasskey::label).containsExactly("laptop");
        assertThat(jdbc.sql("SELECT actor FROM owner_audit WHERE operation = 'PASSKEY_REGISTERED' AND detail = 'label=laptop'")
                .query(String.class).list()).containsExactly("code:enroll");

        Browser signedIn = PasskeyCeremonies.signIn(mvc, added);
        String id = "e" + unique();
        signedIn.perform(signedIn.form("/projects", project(id), signedIn.csrfOf("/projects")))
                .andExpect(status().is3xxRedirection());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM project WHERE id = :id").param("id", id).query(Integer.class).single())
                .isEqualTo(1);

        Browser closing = Browser.signedIn(mvc);
        closing.perform(closing.form("/passkeys/revoke", Form.of("credentialId", added.credentialId()),
                closing.csrfOf("/passkeys")).accept(MediaType.APPLICATION_JSON)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSKEY_LAST_KEY"));
        assertThat(passkeys.live()).extracting(OwnerPasskey::credentialId).containsExactly(added.credentialId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7825")
    @Test
    @DisplayName("PSK-ENR-06: while a passkey is live the registration endpoints answer 409 PASSKEY_ALREADY_REGISTERED (the options and "
            + "the credential, in English and in Korean) and no row is added: no credential, counter or audit row")
    void enr06_aSecondPasskeyIsRefusedAtTheEndpoints() throws Exception {
        Browser first = enrol();
        Browser second = anotherEnrolment();
        PasskeyCeremonies.register(first, new SoftwarePasskey(), "only-one");
        int passkeyRows = count(Counted.PASSKEYS);
        int counterRows = count(Counted.PASSKEY_COUNTERS);
        int auditRows = count(Counted.OWNER_AUDIT);
        SoftwarePasskey other = new SoftwarePasskey();
        String body = PasskeyCeremonies.registrationBody(other.registration("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                TestPasskeys.RP_ID, TestPasskeys.ORIGIN), "second");

        assertRefused(second, "/webauthn/register/options", null, "en");
        assertRefused(second, "/webauthn/register", body, "en");
        assertRefused(second, "/webauthn/register/options", null, "ko");
        String csrf = second.csrfOf("/passkeys");
        second.perform(post(second, "/webauthn/register", csrf, body).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(
                        org.hamcrest.Matchers.containsString("하나만")));
        second.perform(post(second, "/webauthn/register", csrf, body).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(
                        org.hamcrest.Matchers.containsString("Only one passkey")));

        assertThat(count(Counted.PASSKEYS)).isEqualTo(passkeyRows);
        assertThat(count(Counted.PASSKEY_COUNTERS)).isEqualTo(counterRows);
        assertThat(count(Counted.OWNER_AUDIT)).isEqualTo(auditRows);
        assertThat(passkeys.live()).extracting(OwnerPasskey::label).containsExactly("only-one");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7826")
    @Test
    @DisplayName("PSK-ENR-07: the passkey page is told that the registration is open only while no passkey is live, in the enrolment "
            + "session and the owner session, in English and Korean")
    void enr07_thePageShowsTheNoticeInsteadOfTheButton() throws Exception {
        Browser empty = enrol();
        Browser owner = Browser.signedIn(mvc);

        Page registering = empty.page("/passkeys");
        Page ownerEmpty = owner.page("/passkeys");

        assertThat(registering.flag("/enrolling")).isTrue();
        assertThat(registering.flag("/registrationOpen")).isTrue();
        assertThat(ownerEmpty.at("/enrolling").asBoolean(true)).isFalse();
        assertThat(ownerEmpty.flag("/registrationOpen")).isTrue();

        Browser second = anotherEnrolment();
        PasskeyCeremonies.register(empty, new SoftwarePasskey(), "page-test");

        for (Browser browser : new Browser[] {second, owner}) {
            for (String language : new String[] {"en", "ko"}) {
                Page page = Page.of(browser.perform(browser.get("/passkeys").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                        .andExpect(status().isOk()));
                assertThat(page.text("/app/locale")).isEqualTo(language);
                assertThat(page.at("/registrationOpen").asBoolean(true)).isFalse();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7827")
    @Test
    @DisplayName("PSK-ENR-08: after the reset (passkey-code --remove-existing) the passkey registers again: the old one is closed (a "
            + "revocation row, its credential row stays), the new one is the one live passkey and signs in")
    void enr08_aNewPasskeyRegistersAfterTheReset() throws Exception {
        Browser first = enrol();
        SoftwarePasskey old = new SoftwarePasskey();
        PasskeyCeremonies.register(first, old, "old");
        int credentialRows = count(Counted.PASSKEYS);

        Browser again = enrol();
        SoftwarePasskey replacement = new SoftwarePasskey();
        PasskeyCeremonies.register(again, replacement, "replacement");

        assertThat(passkeys.live()).extracting(OwnerPasskey::credentialId).containsExactly(replacement.credentialId());
        assertThat(passkeys.findLive(old.credentialId())).isEmpty();
        assertThat(count(Counted.PASSKEYS)).as("the closed credential row stays").isEqualTo(credentialRows + 1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_passkey_revocation WHERE credential_id = :id")
                .param("id", old.credentialId()).query(Integer.class).single()).isEqualTo(1);
        PasskeyCeremonies.signIn(mvc, replacement);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7828")
    @Test
    @DisplayName("PSK-ENR-09: an installation that already holds two live passkeys keeps them: both sign in, a new registration is "
            + "refused, one can be closed on the page, the last one cannot, and the registration is open again only after the reset")
    void enr09_anInstallationWithTwoPasskeysKeepsThem() throws Exception {
        passkeys.issueCode(TestOwners.OWNER, true);
        SoftwarePasskey one = new SoftwarePasskey();
        SoftwarePasskey two = new SoftwarePasskey();
        legacy(one, "legacy-one");
        legacy(two, "legacy-two");
        Browser enrolling = anotherEnrolment();
        int passkeyRows = count(Counted.PASSKEYS);

        PasskeyCeremonies.signIn(mvc, one);
        PasskeyCeremonies.signIn(mvc, two);
        assertRefused(enrolling, "/webauthn/register/options", null, "en");
        assertThat(passkeys.live()).as("nothing is closed automatically").hasSize(2);
        assertThat(count(Counted.PASSKEYS)).isEqualTo(passkeyRows);

        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form("/passkeys/revoke", Form.of("credentialId", one.credentialId()), owner.csrfOf("/passkeys")))
                .andExpect(status().is3xxRedirection());
        owner.perform(owner.form("/passkeys/revoke", Form.of("credentialId", two.credentialId()), owner.csrfOf("/passkeys"))
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSKEY_LAST_KEY"));
        assertRefused(enrolling, "/webauthn/register/options", null, "en");
        assertThat(passkeys.live()).extracting(OwnerPasskey::credentialId).containsExactly(two.credentialId());

        Browser reset = enrol();
        PasskeyCeremonies.register(reset, new SoftwarePasskey(), "after-reset");
        assertThat(passkeys.live()).extracting(OwnerPasskey::label).containsExactly("after-reset");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10674")
    @Test
    @DisplayName("the login page offers the registration with a one-time code only while no passkey is live")
    void theLoginPageHidesTheRegistrationOnceAPasskeyIsLive() throws Exception {
        Browser enrolling = enrol();
        assertThat(new Browser(mvc).page("/login").flag("/enrollment")).isTrue();

        PasskeyCeremonies.register(enrolling, new SoftwarePasskey(), "registered");

        assertThat(new Browser(mvc).page("/login").at("/enrollment").asBoolean(true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7829")
    @Test
    @DisplayName("SEC-AW-01: WebAuthn signatureCount advances monotonically in V13 owner_passkey_counter and rejects rolled-back or "
            + "cloned assertions")
    void aw01_signCountRollbackIsRejectedWhileAdvancingCounterSucceeds() throws Exception {
        Browser enrolling = enrol();
        SoftwarePasskey hw = new SoftwarePasskey();
        PasskeyCeremonies.register(enrolling, hw, "hw-key");

        // First sign-in with signCount=10 succeeds and persists 10
        Browser b1 = new Browser(mvc);
        String c1 = b1.csrfOf("/login");
        String ch1 = JsonPath.read(b1.perform(post(b1, "/webauthn/authenticate/options", c1, null))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.challenge");
        b1.perform(post(b1, "/login/webauthn", c1,
                loginBody(hw.assertionWithSignCount(ch1, TestPasskeys.RP_ID, TestPasskeys.ORIGIN, 10))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(true));
        assertThat(passkeys.findLive(hw.credentialId()).orElseThrow().signatureCount()).isEqualTo(10L);

        // Cloned/replayed assertion with signCount=10 (not greater than stored 10) must be rejected
        Browser b2 = new Browser(mvc);
        String c2 = b2.csrfOf("/login");
        String ch2 = JsonPath.read(b2.perform(post(b2, "/webauthn/authenticate/options", c2, null))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.challenge");
        MvcResult replay = b2.perform(post(b2, "/login/webauthn", c2,
                loginBody(hw.assertionWithSignCount(ch2, TestPasskeys.RP_ID, TestPasskeys.ORIGIN, 10)))).andReturn();
        assertThat(replay.getResponse().getStatus()).isGreaterThanOrEqualTo(400);

        // Advancing counter to signCount=11 succeeds and persists 11
        Browser b3 = new Browser(mvc);
        String c3 = b3.csrfOf("/login");
        String ch3 = JsonPath.read(b3.perform(post(b3, "/webauthn/authenticate/options", c3, null))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.challenge");
        b3.perform(post(b3, "/login/webauthn", c3,
                loginBody(hw.assertionWithSignCount(ch3, TestPasskeys.RP_ID, TestPasskeys.ORIGIN, 11))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(true));
        assertThat(passkeys.findLive(hw.credentialId()).orElseThrow().signatureCount()).isEqualTo(11L);
    }
}
