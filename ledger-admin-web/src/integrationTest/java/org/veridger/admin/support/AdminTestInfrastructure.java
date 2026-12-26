// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.time.Clock;
import org.veridger.admin.console.ConsoleConfiguration;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.database.repository.PasskeyCodeRepository;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.domain.model.PasskeyUser;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.ClonedDataSourceConfiguration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.veridger.testplatform.database.TestSql;

/**
 * What the admin tests add to the application under test: the PostgreSQL of the test PC (the {@code DataSource} of
 * {@link ClonedDataSourceConfiguration}: a database of the context copied from the migrated template, whose schema the real
 * {@code db/V*.sql} files built and the {@link ClonedDatabaseInitializer} names), a clock that tests move, releases that no
 * network is needed for, and the defect categories of an installation that has been set up. The product ships no driver; the
 * test class path has the PostgreSQL driver.
 *
 * <p>Its beans stand on the console ({@link ConsoleConfiguration}: the services, the verifier of attestations, the passkeys) and
 * on the JDBC transaction manager that Spring Boot makes for the data source ({@link DataSourceTransactionManagerAutoConfiguration}),
 * so it imports both: the application under test imports the same classes, and Spring registers each of them once.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({ConsoleConfiguration.class, ClonedDataSourceConfiguration.class})
@ImportAutoConfiguration(DataSourceTransactionManagerAutoConfiguration.class)
public class AdminTestInfrastructure {

    /** Present once the categories are in the database. */
    public record CategoriesSeeded() {
    }

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock();
    }

    /** The monotonic time source of the budget of credential checks: it moves with the test clock, not with the system. */
    @Bean
    @Primary
    java.util.function.LongSupplier testTicker(MutableClock clock) {
        return clock.ticker();
    }

    /** Nobody waits in a test: the delay that a check of a credential was given is recorded instead of slept. */
    @Bean
    @Primary
    RecordingLoginDelay recordingLoginDelay() {
        return new RecordingLoginDelay();
    }

    /** The releases of the update check: the tests do not ask GitHub. */
    @Bean
    @Primary
    StandInReleases standInReleases() {
        return new StandInReleases();
    }

    /** The host key pair of the test PC: the hook of the seeds, which write through the services as plain authors. */
    @Bean
    TestKeyRing testKeyRing() {
        return new TestKeyRing();
    }

    /** Signs the plain authors of the seeds with the host key of the test PC and hands them to the real verifier. */
    @Bean
    @Primary
    SigningAttestationVerifier signingAttestationVerifier(SignedAttestationVerifier real, TestKeyRing keys, Clock clock,
            HostKeyService hostKeys, PlatformTransactionManager transactions) {
        return new SigningAttestationVerifier(real, keys, clock, hostKeys, transactions);
    }

    /** The property that a test class sets to {@code false} for a context whose database has no live passkey (the registration). */
    public static final String OWNER_PASSKEY_PROPERTY = "admin.test.owner-passkey";

    /** Present once the passkey of the owner is registered. */
    public record PasskeyRegistered() {
    }

    /**
     * The passkey of the owner ({@link TestPasskeys#OWNER}) in the database of the context, as the registration made it: the
     * owner entity and the credential with its attestation object. The sign-in itself is not played here (a test that is about
     * the sign-in does it through the endpoints); a test that is about something else signs in with the session of a signed-in
     * browser and approves its writes with this passkey ({@code Browser}). Only one passkey may be live, so the tests of the
     * registration itself run in a context of their own without it ({@link #OWNER_PASSKEY_PROPERTY} {@code false}).
     */
    @Bean
    @ConditionalOnProperty(name = OWNER_PASSKEY_PROPERTY, havingValue = "true", matchIfMissing = true)
    PasskeyRegistered passkeyRegistered(PasskeyService passkeys) {
        passkeys.saveOwner(new PasskeyUser(TestPasskeys.USER_ID, "owner", "Owner"));
        passkeys.save(new NewPasskey(TestPasskeys.OWNER.credentialId(), TestPasskeys.USER_ID,
                TestPasskeys.OWNER.publicKey(), 0, 1, 0, 0, "", TestPasskeys.OWNER.attestationObject(TestPasskeys.RP_ID),
                "test passkey"), TestOwners.OWNER);
        return new PasskeyRegistered();
    }

    /** Codes for the tests of the enrolment session in a context where the passkey of the owner is live. */
    @Bean
    EnrolmentCodes enrolmentCodes(PasskeyCodeRepository codes, TestSql jdbc, Clock clock) {
        return new EnrolmentCodes(codes, jdbc, clock);
    }

    @Bean
    CategoriesSeeded categoriesSeeded(CommonCodeService codes) {
        codes.set(new CodeCommand("ISSUE_CATEGORY", "ARC", "구조", "Architecture", null, null, 1, "ACTIVE"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", "RETIRED", "폐기", "Retired", null, null, 9, "INACTIVE"), TestOwners.OWNER);
        return new CategoriesSeeded();
    }
}
