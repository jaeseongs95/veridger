// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.cli.support.CliExtension.folderNeverMade;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.PublicKeys;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.OpenCli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.SharedLedger;
import org.veridger.cli.support.TestLedgerDatabase;

/**
 * CLI-HK-01 to CLI-HK-12: {@code host-key-register}, {@code host-key-revoke} and {@code host-key-list} on the real wiring. The
 * application context is the real one (the real {@code HostKeyService}, repositories and transaction manager; no mock) over a
 * ledger in the PostgreSQL of the test PC that the real migrator built; the test reads {@code host_key} and
 * {@code owner_audit} afterward. The tests share the ledger, whose rows are put back after each, and one open program for the
 * lines beside the one that a test starts the application with.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HostKeyCommandsTest {

    private static final String USER = "alice";
    private static final String LABEL = "work-pc";

    private static final String LIVE_KEYS = "SELECT label, fingerprint, public_key, registered_by FROM host_key "
            + "WHERE revoked_at IS NULL ORDER BY id";
    private static final String CLOSED_KEYS = "SELECT label, fingerprint FROM host_key WHERE revoked_at IS NOT NULL ORDER BY id";
    private static final String AUDIT = "SELECT actor, operation, subject, detail FROM owner_audit ORDER BY id";

    @TempDir
    Path tmp;

    private final SharedLedger database;
    private final OpenCli program;

    HostKeyCommandsTest(Cli cli) {
        database = new SharedLedger(TestLedgerDatabase.migrated());
        program = cli.withDatabase(database.dataSource()).asProcessUser(USER)
                .open(folderNeverMade(), null, new RecordingOutput(), "host-key-list");
    }

    @AfterEach
    void putTheRowsBack() {
        database.reset();
    }

    @AfterAll
    void close() {
        program.close();
        database.close();
    }

    private static KeyPair pair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String fingerprint(KeyPair pair) {
        return PublicKeys.fingerprint(pair.getPublic());
    }

    private static String block(String server, KeyPair pair) {
        return "server: " + server + "\npublic-key: " + PublicKeys.encode(pair.getPublic()) + "\nfingerprint: "
                + fingerprint(pair) + "\n";
    }

    private Outcome run(Cli cli, RecordingOutput output, String... line) {
        return cli.withDatabase(database.dataSource()).asProcessUser(USER).run(tmp.resolve("secrets"), null, output, line);
    }

    private Outcome register(RecordingOutput output, String label, KeyPair pair) {
        return program.run(output, "host-key-register", label, PublicKeys.encode(pair.getPublic()), fingerprint(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8981")
    @Test
    @DisplayName("CLI-HK-01 host-key-register on the real wiring stores one live host_key row with the label, the fingerprint, the canonical key and cli:<process user>, and prints them")
    void storesTheKey(Cli cli) {
        KeyPair pair = pair();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "host-key-register", LABEL, PublicKeys.encode(pair.getPublic()),
                fingerprint(pair));

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        List<Map<String, @Nullable Object>> live = database.jdbc().sql(LIVE_KEYS).query().listOfRows();
        assertThat(live).hasSize(1);
        assertThat(live.getFirst().get("label")).isEqualTo(LABEL);
        assertThat(live.getFirst().get("fingerprint")).isEqualTo(fingerprint(pair));
        assertThat(live.getFirst().get("public_key")).isEqualTo(PublicKeys.encode(pair.getPublic()));
        assertThat(live.getFirst().get("registered_by")).isEqualTo("cli:" + USER);
        assertThat(database.jdbc().sql(CLOSED_KEYS).query().listOfRows()).isEmpty();
        assertThat(output.info()).contains(LABEL).contains(fingerprint(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8982")
    @Test
    @DisplayName("CLI-HK-02 the registration is in the owner audit trail: actor cli:<process user>, operation HOST_KEY_REGISTERED, the label as subject and the fingerprint in the detail")
    void auditsTheRegistration() {
        KeyPair pair = pair();

        assertThat(register(new RecordingOutput(), LABEL, pair).exitCode()).isZero();

        List<Map<String, @Nullable Object>> audit = database.jdbc().sql(AUDIT).query().listOfRows();
        assertThat(audit).hasSize(1);
        assertThat(audit.getFirst().get("actor")).isEqualTo("cli:" + USER);
        assertThat(audit.getFirst().get("operation")).isEqualTo("HOST_KEY_REGISTERED");
        assertThat(audit.getFirst().get("subject")).isEqualTo(LABEL);
        assertThat((String) audit.getFirst().get("detail")).contains(fingerprint(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8983")
    @Test
    @DisplayName("CLI-HK-03 the whole block of the hook command host-key (server, public-key, fingerprint) is accepted in place of the key, and the server is shown next to the fingerprint")
    void acceptsTheBlock() {
        KeyPair pair = pair();
        RecordingOutput output = new RecordingOutput();

        Outcome result = program.run(output, "host-key-register", LABEL, block("test.ledger", pair), fingerprint(pair));

        assertThat(result.exitCode()).isZero();
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).hasSize(1);
        assertThat(output.info()).contains("test.ledger").contains(fingerprint(pair));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8984")
    @Test
    @DisplayName("CLI-HK-04 a fingerprint that is not the one of the key is FINGERPRINT_MISMATCH (exit 1) showing the fingerprint of the key; the fingerprint may be in upper case; nothing is stored or audited")
    void refusesAWrongFingerprint(Cli cli, CapturedOutput captured) {
        KeyPair pair = pair();

        Outcome wrong = run(cli, new RecordingOutput(), "host-key-register", LABEL, PublicKeys.encode(pair.getPublic()),
                fingerprint(pair()));

        assertThat(wrong.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(wrong.code()).contains(ErrorCode.FINGERPRINT_MISMATCH);
        assertThat(wrong.refusal().orElseThrow().arguments()).containsExactly(fingerprint(pair));
        assertThat(captured.getAll()).contains(fingerprint(pair));
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();

        Outcome upper = program.run(new RecordingOutput(), "host-key-register", LABEL, PublicKeys.encode(pair.getPublic()),
                "  " + fingerprint(pair).toUpperCase(Locale.ROOT) + " ");
        assertThat(upper.exitCode()).isZero();
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8985")
    @Test
    @DisplayName("CLI-HK-05 a text that is not an Ed25519 key is INVALID_PUBLIC_KEY and a block with a missing or extra line is INVALID_KEY_BLOCK (exit 1); nothing is stored")
    void refusesBadKeysAndBlocks() {
        KeyPair pair = pair();
        String fingerprint = fingerprint(pair);

        Outcome notAKey = program.run(new RecordingOutput(), "host-key-register", LABEL, "not a key", fingerprint);
        Outcome badBlockKey = program.run(new RecordingOutput(), "host-key-register", LABEL,
                "server: ledger\npublic-key: AAAA\nfingerprint: " + fingerprint + "\n", fingerprint);
        Outcome missingLine = program.run(new RecordingOutput(), "host-key-register", LABEL,
                "server: ledger\npublic-key: " + PublicKeys.encode(pair.getPublic()) + "\n", fingerprint);
        Outcome oldBlock = program.run(new RecordingOutput(), "host-key-register", LABEL,
                block("ledger", pair) + "author: claude:a\n", fingerprint);

        assertThat(notAKey.code()).contains(ErrorCode.INVALID_PUBLIC_KEY);
        assertThat(badBlockKey.code()).contains(ErrorCode.INVALID_PUBLIC_KEY);
        assertThat(missingLine.code()).contains(ErrorCode.INVALID_KEY_BLOCK);
        assertThat(oldBlock.code()).contains(ErrorCode.INVALID_KEY_BLOCK);
        for (Outcome refused : List.of(notAKey, badBlockKey, missingLine, oldBlock)) {
            assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        }
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8986")
    @Test
    @DisplayName("CLI-HK-06 registering the same key under the same label again succeeds and changes nothing: one live row, one audit row")
    void isIdempotent() {
        KeyPair pair = pair();
        assertThat(register(new RecordingOutput(), LABEL, pair).exitCode()).isZero();
        RecordingOutput output = new RecordingOutput();

        Outcome again = register(output, LABEL, pair);

        assertThat(again.exitCode()).isZero();
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).hasSize(1);
        assertThat(database.jdbc().sql(CLOSED_KEYS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).hasSize(1);
        assertThat(output.info()).contains("nothing was changed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8987")
    @Test
    @DisplayName("CLI-HK-07 the same key under another label, and another key under a live label, are HOST_KEY_IN_USE (exit 1); no second row, no audit row")
    void refusesDuplicates() {
        KeyPair pair = pair();
        assertThat(register(new RecordingOutput(), LABEL, pair).exitCode()).isZero();

        Outcome otherLabel = register(new RecordingOutput(), "home-pc", pair);
        Outcome otherKey = register(new RecordingOutput(), LABEL, pair());

        for (Outcome refused : List.of(otherLabel, otherKey)) {
            assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(refused.code()).contains(ErrorCode.HOST_KEY_IN_USE);
        }
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).hasSize(1);
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8988")
    @Test
    @DisplayName("CLI-HK-08 a label that is not a label (a space, a colon, the form of a fingerprint) is INVALID_HOST_LABEL (exit 1) and registers nothing")
    void refusesAnInvalidLabel() {
        KeyPair pair = pair();
        for (String label : List.of("work pc", "a:b", fingerprint(pair), "-x")) {
            Outcome result = register(new RecordingOutput(), label, pair);

            assertThat(result.exitCode()).as(label).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).as(label).contains(ErrorCode.INVALID_HOST_LABEL);
        }
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8989")
    @Test
    @DisplayName("CLI-HK-09 the number of operands is checked: fewer than three is MISSING_ARGUMENT and more than three is TOO_MANY_ARGUMENTS (usage, exit 2)")
    void checksTheOperands() {
        KeyPair pair = pair();
        Outcome few = program.run(new RecordingOutput(), "host-key-register", LABEL, PublicKeys.encode(pair.getPublic()));
        Outcome many = program.run(new RecordingOutput(), "host-key-register", LABEL, PublicKeys.encode(pair.getPublic()),
                fingerprint(pair), "extra");

        assertThat(few.code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(many.code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(few.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(many.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8990")
    @Test
    @DisplayName("CLI-HK-10 host-key-revoke closes the key by its fingerprint (any letter case) or by its label: the row stays, closed, HOST_KEY_REVOKED is audited with cli:<process user>; a second revoke is NO_LIVE_HOST_KEY; the label can be used again")
    void revokes(Cli cli) {
        KeyPair byFingerprint = pair();
        KeyPair byLabel = pair();
        assertThat(register(new RecordingOutput(), LABEL, byFingerprint).exitCode()).isZero();
        assertThat(register(new RecordingOutput(), "home-pc", byLabel).exitCode()).isZero();
        RecordingOutput output = new RecordingOutput();

        Outcome one = run(cli, output, "host-key-revoke", fingerprint(byFingerprint).toUpperCase(Locale.ROOT));
        Outcome two = program.run(new RecordingOutput(), "host-key-revoke", "home-pc");

        assertThat(one.exitCode()).isZero();
        assertThat(two.exitCode()).isZero();
        assertThat(database.jdbc().sql(LIVE_KEYS).query().listOfRows()).isEmpty();
        assertThat(database.jdbc().sql(CLOSED_KEYS).query().listOfRows()).hasSize(2);
        List<Map<String, @Nullable Object>> audit = database.jdbc().sql(AUDIT).query().listOfRows();
        assertThat(audit).hasSize(4);
        assertThat(audit.get(2).get("actor")).isEqualTo("cli:" + USER);
        assertThat(audit.get(2).get("operation")).isEqualTo("HOST_KEY_REVOKED");
        assertThat(audit.get(2).get("subject")).isEqualTo(LABEL);
        assertThat((String) audit.get(2).get("detail")).contains(fingerprint(byFingerprint));
        assertThat(output.info()).contains(LABEL).contains(fingerprint(byFingerprint));

        Outcome again = program.run(new RecordingOutput(), "host-key-revoke", LABEL);
        assertThat(again.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(again.code()).contains(ErrorCode.NO_LIVE_HOST_KEY);
        assertThat(register(new RecordingOutput(), LABEL, pair()).exitCode()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8991")
    @Test
    @DisplayName("CLI-HK-11 host-key-revoke needs exactly one operand: none is MISSING_ARGUMENT, two are TOO_MANY_ARGUMENTS; an unknown key is NO_LIVE_HOST_KEY and nothing is audited")
    void revokeChecksItsOperands() {
        Outcome none = program.run(new RecordingOutput(), "host-key-revoke");
        Outcome two = program.run(new RecordingOutput(), "host-key-revoke", "a", "b");
        Outcome unknown = program.run(new RecordingOutput(), "host-key-revoke", "nobody");

        assertThat(none.code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(two.code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(unknown.code()).contains(ErrorCode.NO_LIVE_HOST_KEY);
        assertThat(unknown.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(database.jdbc().sql(AUDIT).query().listOfRows()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8992")
    @Test
    @DisplayName("CLI-HK-12 host-key-list prints one line per live key (label, fingerprint, time, registrar) ordered by label, no closed key and no public key; none is said once")
    void lists(Cli cli) {
        RecordingOutput none = new RecordingOutput();
        assertThat(program.run(none, "host-key-list").exitCode()).isZero();
        assertThat(none.info()).contains("no live host keys");

        KeyPair beta = pair();
        KeyPair alpha = pair();
        KeyPair gone = pair();
        register(new RecordingOutput(), "beta-pc", beta);
        register(new RecordingOutput(), "alpha-pc", alpha);
        register(new RecordingOutput(), "gone-pc", gone);
        program.run(new RecordingOutput(), "host-key-revoke", "gone-pc");
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "host-key-list");

        assertThat(result.exitCode()).isZero();
        assertThat(output.info()).contains("alpha-pc " + fingerprint(alpha)).contains("beta-pc " + fingerprint(beta))
                .contains("cli:" + USER).doesNotContain("gone-pc").doesNotContain(PublicKeys.encode(alpha.getPublic()));
        assertThat(output.info().indexOf("alpha-pc")).isLessThan(output.info().indexOf("beta-pc"));
        Outcome extra = program.run(new RecordingOutput(), "host-key-list", "now");
        assertThat(extra.code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
    }
}
