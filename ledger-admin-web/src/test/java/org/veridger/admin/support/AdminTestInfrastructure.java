// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.time.Clock;
import java.util.List;
import javax.sql.DataSource;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.database.repository.PasskeyCodeRepository;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.domain.model.PasskeyUser;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.database.schema.SchemaProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDataSourceConfiguration;
import org.veridger.testing.database.TestSchemaInitializer;

/**
 * What the admin tests add to the application under test: the PostgreSQL of the test PC (the {@code DataSource} of
 * {@link TestDataSourceConfiguration}: the shared pool of the test JVM, every connection in the schema
 * {@code ledger.schema.name} that a {@code TestSchemaInitializer} gave the context), its schema built by the real
 * {@code db/V*.sql} files and the real migrator, a clock that tests move, and the defect categories of an
 * installation that has been set up. The product ships no driver; the test class path has the PostgreSQL driver.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(TestDataSourceConfiguration.class)
public class AdminTestInfrastructure {

    /** Present once the schema is built. */
    public record SchemaMigrated(List<Integer> versions) {
    }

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
    @ConditionalOnProperty(name = "admin.test.moving-ticker", havingValue = "true", matchIfMissing = true)
    java.util.function.LongSupplier testTicker(MutableClock clock) {
        return clock.ticker();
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

    @Bean
    SchemaMigrated schemaMigrated(DataSource dataSource, Clock clock, Environment environment) {
        return new SchemaMigrated(TestSchemaServices.migrator(dataSource,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                        environment.getRequiredProperty(TestSchemaInitializer.SCHEMA_PROPERTY)), clock).migrate());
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
    PasskeyRegistered passkeyRegistered(PasskeyService passkeys, SchemaMigrated schema) {
        passkeys.saveOwner(new PasskeyUser(TestPasskeys.USER_ID, "owner", "Owner"));
        passkeys.save(new NewPasskey(TestPasskeys.OWNER.credentialId(), TestPasskeys.USER_ID,
                TestPasskeys.OWNER.publicKey(), 0, 1, 0, 0, "", TestPasskeys.OWNER.attestationObject(TestPasskeys.RP_ID),
                "test passkey"), TestOwners.OWNER);
        return new PasskeyRegistered();
    }

    /** Codes for the tests of the enrolment session in a context where the passkey of the owner is live. */
    @Bean
    EnrolmentCodes enrolmentCodes(PasskeyCodeRepository codes, Clock clock, SchemaMigrated schema) {
        return new EnrolmentCodes(codes, clock);
    }

    @Bean
    CategoriesSeeded categoriesSeeded(CommonCodeService codes, SchemaMigrated schema) {
        codes.set(new CodeCommand("ISSUE_CATEGORY", "ARC", "구조", "Architecture", null, null, 1, "ACTIVE"), TestOwners.OWNER);
        codes.set(new CodeCommand("ISSUE_CATEGORY", "RETIRED", "폐기", "Retired", null, null, 9, "INACTIVE"), TestOwners.OWNER);
        return new CategoriesSeeded();
    }
}
