// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * OCV-06 .. OCV-07: the upgrade of a 14.1 database (schema V34) that holds data to V35 (the OAuth 2.1 server), on the
 * PostgreSQL of the test PC in a schema of its own. The data of the earlier versions comes through unchanged, the two
 * CHECK lists that V35 replaces accept every earlier value and the new ones, and the application account gets the
 * rights of the grant template only after the operator's grant step, with no right on an earlier table widened.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class OAuthUpgradeTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");

    /** Every owner audit operation that V34 allows (the CHECK list before V35). */
    private static final List<String> V34_OPERATIONS = List.of("GRANT_ISSUED", "GRANT_REVOKED", "SESSION_ALIAS_SET",
            "KEY_REGISTERED", "KEY_REPLACED", "KEY_REVOKED", "HOST_KEY_REGISTERED", "HOST_KEY_REVOKED", "TOKEN_ISSUED",
            "TOKEN_REVOKED", "CODE_SET", "PROJECT_ADDED", "PROJECT_RENAMED", "PROJECT_EDITED", "MILESTONE_CLOSED",
            "MILESTONE_ARCHIVED", "MILESTONE_RESTORED", "MILESTONE_RENAMED", "DRIVER_REGISTERED", "IMPORT",
            "PASSKEY_CODE_ISSUED", "PASSKEY_REGISTERED", "PASSKEY_REVOKED", "PASSKEY_RESET", "ATTACHMENT_REKEY",
            "ORPHANS_PURGED", "ATTACHMENT_LOCATION", "ATTACHMENT_LIMIT", "SESSION_POLICY_SET", "SESSION_REVOKED",
            "SESSION_REVOKED_ALL", "SESSION_COMPROMISE");

    /** The owner audit operations that V35 adds. */
    private static final List<String> V35_OPERATIONS = List.of("OAUTH_CLIENT_ADDED", "OAUTH_CLIENT_REVOKED",
            "OAUTH_GRANT_ISSUED", "OAUTH_GRANT_REVOKED", "OAUTH_KEY_RETIRED", "SIGN_IN_CHANGED");

    private static final List<String> OAUTH_TABLES = List.of("oauth_auth_code", "oauth_client", "oauth_refresh_token",
            "oauth_signing_key", "oauth_token_family");

    /** The tables whose rows a 14.1 installation holds and the upgrade must keep, with the order to read them in. */
    private static final Map<String, String> KEPT_TABLES = Map.of(
            "ledger_session", "author_id, session_no",
            "owner_audit", "id",
            "host_key", "id",
            "admin_session_family", "family_id",
            "id_counter", "name");

    @TempDir
    Path temp;

    private Path shippedFilesUpTo(int version) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("up-to-" + version));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= version) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        return dir;
    }

    private static SchemaMigrator migrator(DataSource owner, Path files) {
        return TestSchemaServices.migrator(owner, new SchemaProperties(files.toUri().toString(), true, null),
                Clock.fixed(T0, java.time.ZoneOffset.UTC));
    }

    /**
     * The grant template of 14.1: the current one without the statements on the tables V35 adds, and without those on the
     * tables of later files, which a V34 database does not have either.
     */
    private static void apply141Grants(JdbcClient owner, String account) {
        String template;
        try {
            template = new ClassPathResource(GrantApplier.TEMPLATE, OAuthUpgradeTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        java.util.Set<String> existing = java.util.Set.copyOf(owner.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list());
        java.util.regex.Pattern onTable = java.util.regex.Pattern.compile(" ON (\\w+) TO ");
        template.lines().filter(line -> line.startsWith("GRANT ") && !line.contains(" oauth_"))
                .filter(line -> {
                    java.util.regex.Matcher table = onTable.matcher(line);
                    return table.find() && existing.contains(table.group(1));
                })
                .map(line -> line.replace("${dml_account}", account).replace(";", ""))
                .forEach(statement -> owner.sql(statement).update());
    }

    private static List<String> rows(JdbcClient jdbc, String table, String order) {
        return jdbc.sql("SELECT * FROM " + table + " ORDER BY " + order).query((rs, n) -> {
            ResultSetMetaData meta = rs.getMetaData();
            List<String> values = new ArrayList<>();
            for (int column = 1; column <= meta.getColumnCount(); column++) {
                values.add(meta.getColumnName(column) + "=" + rs.getString(column));
            }
            return String.join(",", values);
        }).list();
    }

    private static Map<String, List<String>> snapshot(JdbcClient jdbc) {
        Map<String, List<String>> data = new TreeMap<>();
        KEPT_TABLES.forEach((table, order) -> data.put(table, rows(jdbc, table, order)));
        return data;
    }

    /** The table rights of the account in the schema, per table, as sorted privilege names. */
    private static Map<String, TreeSet<String>> rights(JdbcClient owner, String schema, String account) {
        Map<String, TreeSet<String>> rights = new TreeMap<>();
        owner.sql("SELECT table_name, privilege_type FROM information_schema.role_table_grants "
                + "WHERE table_schema = :schema AND grantee = :account")
                .param("schema", schema).param("account", account)
                .query((rs, n) -> rights.computeIfAbsent(rs.getString(1), table -> new TreeSet<>())
                        .add(rs.getString(2)))
                .list();
        return rights;
    }

    private static void seedV34(JdbcClient jdbc) {
        Timestamp ts = Timestamp.from(T0);
        Timestamp later = Timestamp.from(T0.plusSeconds(86_400));
        jdbc.sql("""
                INSERT INTO ledger_session (author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at,
                                            admin_revision)
                VALUES ('claude:upgrade-a', 1, 'first', 'Y', 'N', 0, :ts, 2),
                       ('claude:upgrade-a', 2, NULL, 'N', 'Y', 17, NULL, 0),
                       ('codex:upgrade-b', 1, 'other', 'Y', 'N', 5, :ts, 1)
                """).param("ts", ts).update();
        long id = 9_000;
        for (String operation : V34_OPERATIONS) {
            jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject, detail) "
                    + "VALUES (:id, :ts, 'cli:ops', :op, 'upgrade', 'before V35')")
                    .param("id", id++).param("ts", ts).param("op", operation).update();
        }
        jdbc.sql("UPDATE id_counter SET issued_no = :n WHERE name = 'OWNER_AUDIT'").param("n", id).update();
        jdbc.sql("""
                INSERT INTO host_key (id, label, public_key, fingerprint, registered_by, registered_at, revoked_at, note,
                                      label_key, fingerprint_key)
                VALUES (1, 'Laptop', :pub, :fp1, 'cli:ops', :ts, NULL, 'live', 'LAPTOP', :fp1),
                       (2, 'Old PC', :pub2, :fp2, 'cli:ops', :ts, :later, NULL, 'OLD PC', :fp2)
                """).param("pub", "A".repeat(44)).param("pub2", "B".repeat(44)).param("fp1", "1".repeat(64))
                .param("fp2", "2".repeat(64)).param("ts", ts).param("later", later).update();
        jdbc.sql("UPDATE id_counter SET issued_no = 2 WHERE name = 'HOST_KEY'").update();
        jdbc.sql("""
                INSERT INTO admin_session_family (family_id, owner_identity, principal_name, sign_in_method, client_family,
                                                  client_hash, created_at, last_seen_at, expires_at, revoked_at, revoked_by,
                                                  revocation_reason)
                VALUES ('u-live', 'passkey:owner', 'owner', 'PASSKEY', 'Chrome / Windows', :hash, :ts, :ts, :later,
                        NULL, NULL, NULL),
                       ('u-out', 'token:owner', 'owner', 'TOKEN', 'Chrome / Windows', :hash, :ts, :ts, :later,
                        :ts, 'self', 'LOGOUT')
                """).param("hash", "0".repeat(64)).param("ts", ts).param("later", later).update();
    }

    @Test
    @DisplayName("OCV-06: a V34 database with sessions, owner audit rows of every earlier operation, host keys and admin sessions migrates to V35 with every row unchanged; the owner audit and counter CHECK lists accept every earlier value and the new ones and still refuse an unknown one")
    void v34DataSurvivesTheUpgradeAndTheChecksTakeOldAndNewValues() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(34)).migrate()).endsWith(34);
            seedV34(jdbc);
            Map<String, List<String>> before = snapshot(jdbc);

            assertThat(migrator(owner, shippedFilesUpTo(35)).migrate()).containsExactly(35);

            Map<String, List<String>> after = snapshot(jdbc);
            for (String table : List.of("ledger_session", "owner_audit", "host_key", "admin_session_family")) {
                assertThat(after.get(table)).as(table).isEqualTo(before.get(table)).isNotEmpty();
            }
            List<String> counters = new ArrayList<>(before.get("id_counter"));
            counters.add("name=OAUTH_AUTH_CODE,issued_no=0");
            counters.add("name=OAUTH_SIGNING_KEY,issued_no=0");
            assertThat(after.get("id_counter")).containsExactlyInAnyOrderElementsOf(counters);
            for (String table : OAUTH_TABLES) {
                assertThat(jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single()).as(table).isZero();
            }

            long id = 20_000;
            Timestamp ts = Timestamp.from(T0);
            for (String operation : concat(V34_OPERATIONS, V35_OPERATIONS)) {
                assertThat(jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                        + "VALUES (:id, :ts, 'cli:ops', :op, 'after V35')").param("id", id++).param("ts", ts)
                        .param("op", operation).update()).as(operation).isEqualTo(1);
            }
            long unknownId = id;
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                    + "VALUES (:id, :ts, 'cli:ops', 'NOT_AN_OPERATION', 'after V35')").param("id", unknownId)
                    .param("ts", ts).update()).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO id_counter (name, issued_no) VALUES ('OAUTH_OTHER', 0)")
                    .update()).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.sql("UPDATE id_counter SET issued_no = issued_no + 1 WHERE name IN "
                    + "('OAUTH_SIGNING_KEY', 'OAUTH_AUTH_CODE', 'HOST_KEY', 'OWNER_AUDIT')").update()).isEqualTo(4);
        }
    }

    @Test
    @DisplayName("OCV-07: after the upgrade of a granted V34 database the application account has no right on the OAuth tables until the grant step runs; then it has exactly SELECT, INSERT and UPDATE on the signing keys and SELECT, INSERT, UPDATE and DELETE on the other four OAuth tables, and its rights on every earlier table are those it had before")
    void theUpgradeGrantsLeastPrivilege() throws IOException {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (TestSchema schema = database.newSchema()) {
            schema.allowUsage(account);
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            migrator(owner, shippedFilesUpTo(34)).migrate();
            apply141Grants(jdbc, account);
            Map<String, TreeSet<String>> before = rights(jdbc, schema.name(), account);
            assertThat(before).as("the 14.1 grants").containsKey("owner_audit").doesNotContainKeys("oauth_client");

            migrator(owner, shippedFilesUpTo(35)).migrate();
            assertThat(rights(jdbc, schema.name(), account)).as("the migration grants nothing").isEqualTo(before);
            // the grant template is that of the latest schema, which the operator's step runs after every file is applied;
            // the tables of the later files get their own rights, which their own tests check
            migrator(owner, shippedFilesUpTo(Integer.MAX_VALUE)).migrate();

            new GrantApplier(owner).apply(account);
            Map<String, TreeSet<String>> after = rights(jdbc, schema.name(), account);
            Map<String, TreeSet<String>> expected = new LinkedHashMap<>(before);
            expected.put("oauth_signing_key", new TreeSet<>(List.of("INSERT", "SELECT", "UPDATE")));
            for (String table : List.of("oauth_client", "oauth_auth_code", "oauth_token_family", "oauth_refresh_token")) {
                expected.put(table, new TreeSet<>(List.of("DELETE", "INSERT", "SELECT", "UPDATE")));
            }
            Map<String, TreeSet<String>> earlierAndOauth = new LinkedHashMap<>(after);
            earlierAndOauth.keySet().retainAll(expected.keySet());
            assertThat(after).containsKeys(expected.keySet().toArray(String[]::new));
            assertThat(earlierAndOauth).isEqualTo(expected);
            assertThat(after.get("owner_audit")).containsExactly("INSERT", "SELECT");
        }
    }

    @Test
    @DisplayName("upgrading from V39 to V40 preserves existing oauth_auth_code rows and widens client_state to 4096 characters")
    void v39ToV40UpgradePreservesAuthCodesAndWidensClientState() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(39)).migrate()).endsWith(39);

            Timestamp ts = Timestamp.from(T0);
            Timestamp later = Timestamp.from(T0.plusSeconds(120));
            jdbc.sql("""
                    INSERT INTO oauth_client (client_id, secret_hash, client_name, redirect_uris_json, reg_kind,
                                              auth_method, created_at, created_by)
                    VALUES ('oc_v39', NULL, 'Existing Client', '["http://127.0.0.1:8080/cb"]', 'DCR', 'NONE',
                            :ts, 'dcr:anonymous')
                    """).param("ts", ts).update();
            String existingState = "s".repeat(950);
            jdbc.sql("""
                    INSERT INTO oauth_auth_code (id, handoff_hash, code_hash, client_id, author_id, owner_identity,
                                                 redirect_uri, client_state, code_challenge, resource_uri,
                                                 granted_scopes, issued_at, handoff_expires_at, handed_off_at,
                                                 expires_at, consumed_at, family_id)
                    VALUES (1, :hh, NULL, 'oc_v39', 'oauth:v39', 'passkey:owner', 'http://127.0.0.1:8080/cb',
                            :state, 'challenge-v39', 'https://mcp.example.test/mcp', 'mcp:tools', :ts, :later,
                            NULL, :later, NULL, NULL)
                    """).param("hh", "a".repeat(64)).param("state", existingState).param("ts", ts)
                    .param("later", later).update();

            assertThat(migrator(owner, shippedFilesUpTo(40)).migrate()).containsExactly(40);

            assertThat(jdbc.sql("SELECT client_state FROM oauth_auth_code WHERE id = 1").query(String.class).single())
                    .isEqualTo(existingState);

            String longState = "x".repeat(4096);
            assertThat(jdbc.sql("""
                    INSERT INTO oauth_auth_code (id, handoff_hash, code_hash, client_id, author_id, owner_identity,
                                                 redirect_uri, client_state, code_challenge, resource_uri,
                                                 granted_scopes, issued_at, handoff_expires_at, handed_off_at,
                                                 expires_at, consumed_at, family_id)
                    VALUES (2, :hh, NULL, 'oc_v39', 'oauth:v40', 'passkey:owner', 'http://127.0.0.1:8080/cb',
                            :state, 'challenge-v40', 'https://mcp.example.test/mcp', 'mcp:tools', :ts, :later,
                            NULL, :later, NULL, NULL)
                    """).param("hh", "b".repeat(64)).param("state", longState).param("ts", ts)
                    .param("later", later).update()).isEqualTo(1);
            assertThat(jdbc.sql("SELECT client_state FROM oauth_auth_code WHERE id = 2").query(String.class).single())
                    .isEqualTo(longState);
            assertThatThrownBy(() -> jdbc.sql("""
                    INSERT INTO oauth_auth_code (id, handoff_hash, code_hash, client_id, author_id, owner_identity,
                                                 redirect_uri, client_state, code_challenge, resource_uri,
                                                 granted_scopes, issued_at, handoff_expires_at, handed_off_at,
                                                 expires_at, consumed_at, family_id)
                    VALUES (3, :hh, NULL, 'oc_v39', 'oauth:v40-too-long', 'passkey:owner', 'http://127.0.0.1:8080/cb',
                            :state, 'challenge-v40', 'https://mcp.example.test/mcp', 'mcp:tools', :ts, :later,
                            NULL, :later, NULL, NULL)
                    """).param("hh", "c".repeat(64)).param("state", "y".repeat(4097)).param("ts", ts)
                    .param("later", later).update()).isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    @DisplayName("upgrading from V40 to V41 preserves owner_audit rows, accepts OAUTH_CLIENT_EDITED and all earlier actions, and still refuses unknown actions")
    void v40ToV41UpgradeAllowsOAuthClientEditedAudit() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(40)).migrate()).endsWith(40);

            Timestamp ts = Timestamp.from(T0);
            jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject, detail) "
                    + "VALUES (1, :ts, 'passkey:owner', 'OAUTH_CLIENT_ADDED', 'Client', 'before V41')")
                    .param("ts", ts).update();
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                    + "VALUES (2, :ts, 'passkey:owner', 'OAUTH_CLIENT_EDITED', 'oc_1')")
                    .param("ts", ts).update()).isInstanceOf(DataIntegrityViolationException.class);

            assertThat(migrator(owner, shippedFilesUpTo(41)).migrate()).containsExactly(41);

            assertThat(jdbc.sql("SELECT operation FROM owner_audit WHERE id = 1").query(String.class).single())
                    .isEqualTo("OAUTH_CLIENT_ADDED");

            List<OwnerAction> v41Actions = List.of(
                    OwnerAction.GRANT_ISSUED, OwnerAction.GRANT_REVOKED, OwnerAction.SESSION_ALIAS_SET,
                    OwnerAction.KEY_REGISTERED, OwnerAction.KEY_REPLACED, OwnerAction.KEY_REVOKED,
                    OwnerAction.HOST_KEY_REGISTERED, OwnerAction.HOST_KEY_REVOKED,
                    OwnerAction.TOKEN_ISSUED, OwnerAction.TOKEN_REVOKED, OwnerAction.CODE_SET,
                    OwnerAction.PROJECT_ADDED, OwnerAction.PROJECT_RENAMED, OwnerAction.PROJECT_EDITED,
                    OwnerAction.MILESTONE_CLOSED, OwnerAction.MILESTONE_ARCHIVED, OwnerAction.MILESTONE_RESTORED,
                    OwnerAction.MILESTONE_RENAMED, OwnerAction.DRIVER_REGISTERED, OwnerAction.IMPORT,
                    OwnerAction.PASSKEY_CODE_ISSUED, OwnerAction.PASSKEY_REGISTERED, OwnerAction.PASSKEY_REVOKED,
                    OwnerAction.PASSKEY_RESET, OwnerAction.ATTACHMENT_REKEY, OwnerAction.ATTACHMENT_LOCATION,
                    OwnerAction.ATTACHMENT_LIMIT, OwnerAction.ORPHANS_PURGED, OwnerAction.SESSION_POLICY_SET,
                    OwnerAction.SESSION_REVOKED, OwnerAction.SESSION_REVOKED_ALL, OwnerAction.SESSION_COMPROMISE,
                    OwnerAction.OAUTH_CLIENT_ADDED, OwnerAction.OAUTH_CLIENT_EDITED, OwnerAction.OAUTH_CLIENT_REVOKED,
                    OwnerAction.OAUTH_GRANT_ISSUED, OwnerAction.OAUTH_GRANT_REVOKED,
                    OwnerAction.OAUTH_KEY_RETIRED, OwnerAction.SIGN_IN_CHANGED,
                    OwnerAction.CRIT_LINK_RESTORED, OwnerAction.CRIT_LINK_DISCARDED);
            long id = 10;
            for (OwnerAction action : v41Actions) {
                assertThat(jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                        + "VALUES (:id, :ts, 'passkey:owner', :op, 'after V41')")
                        .param("id", id++).param("ts", ts).param("op", action.name()).update())
                        .as(action.name()).isEqualTo(1);
            }
            long unknownId = id;
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                    + "VALUES (:id, :ts, 'passkey:owner', 'OAUTH_CLIENT_RENAMED', 'after V41')")
                    .param("id", unknownId).param("ts", ts).update())
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    @DisplayName("upgrading from V41 to V42 creates oauth_token_policy singleton row and accepts OAUTH_TTL_SET audit action")
    void v41ToV42UpgradeCreatesOAuthTokenPolicyAndAllowsAudit() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(41)).migrate()).endsWith(41);

            Timestamp ts = Timestamp.from(T0);
            assertThatThrownBy(() -> jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                    + "VALUES (1, :ts, 'passkey:owner', 'OAUTH_TTL_SET', 'oauth-token-policy')")
                    .param("ts", ts).update()).isInstanceOf(DataIntegrityViolationException.class);

            assertThat(migrator(owner, shippedFilesUpTo(42)).migrate()).containsExactly(42);

            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1")
                    .query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1 AND access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL")
                    .query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("UPDATE oauth_token_policy SET access_ttl_seconds = 3600, refresh_ttl_seconds = 86400 "
                    + "WHERE id = 1").update()).isEqualTo(1);
            assertThatThrownBy(() -> jdbc.sql("UPDATE oauth_token_policy SET access_ttl_seconds = 3600, "
                    + "refresh_ttl_seconds = 3600 WHERE id = 1").update())
                    .isInstanceOf(DataIntegrityViolationException.class);

            long id = 10;
            for (OwnerAction action : OwnerAction.values()) {
                if (action == OwnerAction.PROJECT_ATTR_DEF
                        || action == OwnerAction.CI_TOKEN_ISSUE
                        || action == OwnerAction.CI_TOKEN_REVOKE
                        || action == OwnerAction.OIDC_TRUST_SET
                        || action == OwnerAction.OAUTH_SETTING_SET
                        || action == OwnerAction.OAUTH_KEY_ROTATE
                        || action == OwnerAction.OAUTH_GRANT_REV_ALL
                        || action == OwnerAction.OAUTH_DCR_PRUNED
                        || action == OwnerAction.OAUTH_CONSENT_CLEAR
                        || action == OwnerAction.RULE_PUBLISH
                        || action == OwnerAction.RULE_SET_EDIT
                        || action == OwnerAction.RULE_SET_LINK
                        || action == OwnerAction.RULE_PROPOSAL_DECIDE
                        || action == OwnerAction.RULE_GATE_OVERRIDE
                        || action == OwnerAction.GRANT_PRESET_ADD
                        || action == OwnerAction.GRANT_PRESET_EDIT
                        || action == OwnerAction.GRANT_PRESET_DEL) {
                    continue; // added by V43, V50, V51, V52, V54
                }
                assertThat(jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                        + "VALUES (:id, :ts, 'passkey:owner', :op, 'after V42')")
                        .param("id", id++).param("ts", ts).param("op", action.name()).update())
                        .as(action.name()).isEqualTo(1);
            }
        }
    }

    @Test
    @DisplayName("upgrading from V49 to V51 creates CI auth and OAuth admin tables, seeds test_ci_gate=N and oauth_setting=ON, and allows all new audit actions")
    void v49ToV51UpgradeCreatesCiAuthAndOAuthAdminTables() throws IOException {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource owner = schema.dataSource();
            JdbcClient jdbc = JdbcClient.create(owner);
            assertThat(migrator(owner, shippedFilesUpTo(49)).migrate()).endsWith(49);

            assertThat(migrator(owner, shippedFilesUpTo(51)).migrate()).containsExactly(50, 51);

            assertThat(jdbc.sql("SELECT default_val FROM project_attr_def WHERE attr_name = 'test_ci_gate'")
                    .query(String.class).single()).isEqualTo("N");
            assertThat(jdbc.sql("SELECT op_state FROM oauth_setting WHERE id = 1")
                    .query(String.class).single()).isEqualTo("ON");

            Timestamp ts = Timestamp.from(T0);
            long id = 100;
            for (OwnerAction action : OwnerAction.values()) {
                if (action == OwnerAction.RULE_PUBLISH
                        || action == OwnerAction.RULE_SET_EDIT
                        || action == OwnerAction.RULE_SET_LINK
                        || action == OwnerAction.RULE_PROPOSAL_DECIDE
                        || action == OwnerAction.RULE_GATE_OVERRIDE
                        || action == OwnerAction.GRANT_PRESET_ADD
                        || action == OwnerAction.GRANT_PRESET_EDIT
                        || action == OwnerAction.GRANT_PRESET_DEL) {
                    continue; // added by V52, V54
                }
                assertThat(jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                        + "VALUES (:id, :ts, 'passkey:owner', :op, 'after V51')")
                        .param("id", id++).param("ts", ts).param("op", action.name()).update())
                        .as(action.name()).isEqualTo(1);
            }
        }
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }
}
