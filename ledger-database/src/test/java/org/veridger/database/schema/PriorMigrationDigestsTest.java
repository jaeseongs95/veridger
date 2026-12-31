// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.schema.SchemaHistory.Verdict;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Verifies that earlier released digests of the edited migrations are accepted as {@link Verdict#INTACT},
 * while tampered digests and mismatched version/file pairs are rejected with {@link InfrastructureCode#SCHEMA_DIGEST_MISMATCH}.
 */
@VeridgerKind("UNIT")
class PriorMigrationDigestsTest {

    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final Sha256 ALL_ZEROS = Sha256.of("0".repeat(64));

    /** The packaged files, read once: every verifier of the class loads them from here and not from the disk again. */
    private static final ResourcePatternResolver PACKAGED_FILES = new HeldResources();
    private static final List<MigrationFile> PACKAGED = MigrationFile.load(PACKAGED_FILES, SchemaProperties.DEFAULT_LOCATION);
    private static final Map<Integer, MigrationFile> PACKAGED_BY_VERSION = PACKAGED.stream()
            .collect(Collectors.toUnmodifiableMap(MigrationFile::version, Function.identity()));

    private record ReleasedDigest(int version, String fileName, Sha256 priorDigest) {
        @Override
        public String toString() {
            return "V" + version + " " + fileName;
        }
    }

    private static final List<ReleasedDigest> RELEASED = List.of(
            new ReleasedDigest(6, "V6__driver_audit_key.sql",
                    Sha256.of("5e55742f11b7d38168aa65390d7ef35392495c518e9f5e4053c2d86d1320cb2c")),
            new ReleasedDigest(31, "V31__admin_sessions.sql",
                    Sha256.of("3401dcd4a1d8d0f5422a89dfdc6d1f6c39b9c0ed0fae84e240cd78a2ca3dad57")),
            new ReleasedDigest(34, "V34__admin_session_sign_in_binding.sql",
                    Sha256.of("a0f453df099dc1bc565d766a8f1ef359180e44529b5f8e96e7785af2e60fb03d")),
            new ReleasedDigest(36, "V36__milestone_order_and_criterion_keys.sql",
                    Sha256.of("027f1ac443c89dabeeeb31e890c4fb923d01e1979ce299b7f8ac01074a8639c8")),
            new ReleasedDigest(37, "V37__architecture_decision_records.sql",
                    Sha256.of("bec1184a7a4a209768b5c656850b40e62ad47466cd51b70f41b4bfc8cd94d22d")),
            new ReleasedDigest(38, "V38__verification_records.sql",
                    Sha256.of("173621fae0b49ae5234fca608a9bf4d4510d56551877540c1d8bc96353e2b8fb")),
            new ReleasedDigest(39, "V39__criterion_version_link_archive.sql",
                    Sha256.of("99330d39cce6ba98230e5f2737823ede9285c11bc0d326d205842a2de51144b7")),
            new ReleasedDigest(41, "V41__oauth_client_edit_audit.sql",
                    Sha256.of("f9cb3da2431d3ef563652754928c8e6540233cc1383c90adb77ca35e0409b177")),
            new ReleasedDigest(42, "V42__oauth_token_policy.sql",
                    Sha256.of("5746ed52af2db85cd2ea51800d738865ce8d534a163ac198205b560eac0902f7")),
            new ReleasedDigest(43, "V43__code_attr_project_attr.sql",
                    Sha256.of("e63b0dd230df271cb0176503b42961b2b2fc4f64adeaa263ea7c3ad729535b76")),
            new ReleasedDigest(44, "V44__test_catalog.sql",
                    Sha256.of("2dbd2e3050791d38f6307519618eff56493fb852d679a745511da6416c270cde")),
            new ReleasedDigest(80, "V80__test_links.sql",
                    Sha256.of("3b09dd0e179bee35d9af897bca35d262c97c6e7cebda2cf552c1d1be8aa2f2ae")),
            new ReleasedDigest(81, "V81__skips_move_no_state.sql",
                    Sha256.of("bc54524960889a49dec6c60c0cb2977a2cafba45d9bca5216cd33b658d14f814")));

    static Stream<ReleasedDigest> releasedDigests() {
        return RELEASED.stream();
    }

    private static MigrationFile packaged(ReleasedDigest entry) {
        MigrationFile file = PACKAGED_BY_VERSION.get(entry.version());
        assertThat(file).as("packaged migration for %s", entry).isNotNull();
        assertThat(file.fileName()).isEqualTo(entry.fileName());
        return file;
    }

    private static Sha256 flipOneBit(Sha256 digest) {
        String hex = digest.hex();
        int lastNibble = Character.digit(hex.charAt(hex.length() - 1), 16);
        return Sha256.of(hex.substring(0, hex.length() - 1) + Integer.toHexString(lastNibble ^ 1));
    }

    private static Row row(int version, String fileName, Sha256 digest, int attempt, Outcome outcome) {
        return new Row(version, attempt, fileName, digest, T0.plusSeconds(attempt), outcome);
    }

    private static SchemaVerifier verifier(List<Row> rows) {
        return new SchemaVerifier(new StubHistoryRepository(rows), PACKAGED_FILES,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, SchemaProperties.DEFAULT_NAME),
                GrantTemplate.packaged());
    }

    private static List<Row> packagedRowsWithOverride(int targetVersion, Sha256 overrideDigest) {
        return PACKAGED.stream()
                .map(file -> row(file.version(), file.fileName(),
                        file.version() == targetVersion ? overrideDigest : file.digest(), 1, Outcome.SUCCEEDED))
                .toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7586")
    @ParameterizedTest
    @MethodSource("releasedDigests")
    @DisplayName("accepts the earlier released digest and current digest as INTACT and applied")
    void acceptspriorAndCurrentDigests(ReleasedDigest entry) {
        MigrationFile file = packaged(entry);
        assertThat(file.digest()).as("the edit changed the digest of %s", entry).isNotEqualTo(entry.priorDigest());

        assertThat(PriorMigrationDigests.isAccepted(file, entry.priorDigest())).isTrue();
        assertThat(PriorMigrationDigests.isAccepted(file, file.digest())).isTrue();

        SchemaHistory priorHistory = new SchemaHistory(List.of(
                row(entry.version(), entry.fileName(), entry.priorDigest(), 1, Outcome.SUCCEEDED)));
        assertThat(priorHistory.verdictOf(file)).isEqualTo(Verdict.INTACT);
        assertThat(priorHistory.isAppliedWithDigestOf(file)).isTrue();

        SchemaHistory currentHistory = new SchemaHistory(List.of(
                row(entry.version(), entry.fileName(), file.digest(), 1, Outcome.SUCCEEDED)));
        assertThat(currentHistory.verdictOf(file)).isEqualTo(Verdict.INTACT);
        assertThat(currentHistory.isAppliedWithDigestOf(file)).isTrue();

        SchemaHistory retriedHistory = new SchemaHistory(List.of(
                row(entry.version(), entry.fileName(), entry.priorDigest(), 1, Outcome.FAILED),
                row(entry.version(), entry.fileName(), entry.priorDigest(), 2, Outcome.SUCCEEDED)));
        assertThat(retriedHistory.verdictOf(file)).isEqualTo(Verdict.INTACT);
        assertThat(retriedHistory.isAppliedWithDigestOf(file)).isTrue();

        SchemaHistory failedOnly = new SchemaHistory(List.of(
                row(entry.version(), entry.fileName(), entry.priorDigest(), 1, Outcome.FAILED)));
        assertThat(failedOnly.verdictOf(file)).isEqualTo(Verdict.FAILED_ONLY);
        assertThat(failedOnly.isAppliedWithDigestOf(file)).isFalse();

        SchemaHistory latestFailed = new SchemaHistory(List.of(
                row(entry.version(), entry.fileName(), entry.priorDigest(), 1, Outcome.SUCCEEDED),
                row(entry.version(), entry.fileName(), entry.priorDigest(), 2, Outcome.FAILED)));
        assertThat(latestFailed.verdictOf(file)).isEqualTo(Verdict.LATEST_FAILED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7587")
    @ParameterizedTest
    @MethodSource("releasedDigests")
    @DisplayName("rejects tampered digests with DIGEST_CHANGED and throws SCHEMA_DIGEST_MISMATCH")
    void rejectsTamperedDigests(ReleasedDigest entry) {
        MigrationFile file = packaged(entry);
        for (Sha256 tampered : List.of(ALL_ZEROS, flipOneBit(entry.priorDigest()), flipOneBit(file.digest()))) {
            assertThat(PriorMigrationDigests.isAccepted(file, tampered)).as("tampered %s for %s", tampered.hex(), entry)
                    .isFalse();

            Row applied = row(entry.version(), entry.fileName(), tampered, 1, Outcome.SUCCEEDED);
            SchemaHistory history = new SchemaHistory(List.of(applied));
            assertThat(history.verdictOf(file)).isEqualTo(Verdict.DIGEST_CHANGED);
            assertThat(history.isAppliedWithDigestOf(file)).isFalse();

            InfrastructureException mismatch = history.digestMismatch(file);
            assertThat(mismatch.code()).isEqualTo(InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
            assertThat(mismatch.args()).containsExactly(
                    String.valueOf(entry.version()), entry.fileName(), tampered.hex(), file.digest().hex());

            InfrastructureException thrown = catchThrowableOfType(InfrastructureException.class,
                    verifier(packagedRowsWithOverride(entry.version(), tampered))::verify);
            assertThat(thrown.code()).isEqualTo(InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
            assertThat(thrown.args()).containsExactly(
                    String.valueOf(entry.version()), entry.fileName(), tampered.hex(), file.digest().hex());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7588")
    @ParameterizedTest
    @MethodSource("releasedDigests")
    @DisplayName("rejects a prior digest paired with a wrong version, wrong file name, or another released migration")
    void rejectsMismatchedVersionOrFileName(ReleasedDigest entry) {
        MigrationFile file = packaged(entry);

        MigrationFile wrongVersion = new MigrationFile(entry.version() + 1, entry.fileName(), file.text(), file.digest());
        assertThat(PriorMigrationDigests.isAccepted(wrongVersion, entry.priorDigest())).isFalse();
        SchemaHistory wrongVersionHistory = new SchemaHistory(List.of(
                row(wrongVersion.version(), wrongVersion.fileName(), entry.priorDigest(), 1, Outcome.SUCCEEDED)));
        assertThat(wrongVersionHistory.verdictOf(wrongVersion)).isEqualTo(Verdict.DIGEST_CHANGED);
        assertThat(wrongVersionHistory.isAppliedWithDigestOf(wrongVersion)).isFalse();

        MigrationFile wrongName = new MigrationFile(entry.version(), "V" + entry.version() + "__other.sql",
                file.text(), file.digest());
        assertThat(PriorMigrationDigests.isAccepted(wrongName, entry.priorDigest())).isFalse();
        SchemaHistory wrongNameHistory = new SchemaHistory(List.of(
                row(wrongName.version(), wrongName.fileName(), entry.priorDigest(), 1, Outcome.SUCCEEDED)));
        assertThat(wrongNameHistory.verdictOf(wrongName)).isEqualTo(Verdict.DIGEST_CHANGED);
        assertThat(wrongNameHistory.isAppliedWithDigestOf(wrongName)).isFalse();

        for (ReleasedDigest other : RELEASED) {
            if (other.version() == entry.version()) {
                continue;
            }
            assertThat(PriorMigrationDigests.isAccepted(file, other.priorDigest()))
                    .as("%s must not accept digest from %s", entry, other)
                    .isFalse();
            SchemaHistory crossHistory = new SchemaHistory(List.of(
                    row(entry.version(), entry.fileName(), other.priorDigest(), 1, Outcome.SUCCEEDED)));
            assertThat(crossHistory.verdictOf(file)).isEqualTo(Verdict.DIGEST_CHANGED);
            assertThat(crossHistory.isAppliedWithDigestOf(file)).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7589")
    @Test
    @DisplayName("SchemaVerifier accepts a full history using every earlier released digest")
    void verifierAcceptsEveryPriorDigest() {
        Map<Integer, Sha256> priorByVersion = RELEASED.stream()
                .collect(Collectors.toUnmodifiableMap(ReleasedDigest::version, ReleasedDigest::priorDigest));
        List<Row> rows = PACKAGED.stream()
                .map(file -> row(file.version(), file.fileName(),
                        priorByVersion.getOrDefault(file.version(), file.digest()), 1, Outcome.SUCCEEDED))
                .toList();

        verifier(rows).verify();
    }

    /** Answers the packaged migration files from memory, with their names. */
    private static final class HeldResources extends PathMatchingResourcePatternResolver {

        private final String pattern;
        private final Resource[] files;

        HeldResources() {
            this.pattern = SchemaProperties.DEFAULT_LOCATION + "*";
            try {
                this.files = Arrays.stream(super.getResources(pattern)).filter(Resource::isReadable)
                        .map(HeldResources::held).toArray(Resource[]::new);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private static Resource held(Resource file) {
            try {
                String name = file.getFilename();
                return new ByteArrayResource(file.getContentAsByteArray()) {

                    @Override
                    public @Nullable String getFilename() {
                        return name;
                    }
                };
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override
        public Resource[] getResources(String locationPattern) throws IOException {
            return Objects.equals(locationPattern, pattern) ? files.clone() : super.getResources(locationPattern);
        }
    }

    private static final class StubHistoryRepository extends SchemaHistoryRepository {

        @Getter
        private final List<Row> rows;

        StubHistoryRepository(List<Row> rows) {
            super(mock(JdbcClient.class), mock(DataSource.class));
            this.rows = rows;
        }

        @Override
        public SchemaHistoryRepository.Session session() {
            return new SchemaHistoryRepository.Session("app", SchemaProperties.DEFAULT_NAME);
        }

        @Override
        public boolean tableExists() {
            return true;
        }

        @Override
        public void probeRead(String table) {
            // readable in this stub
        }

        @Override
        public Set<String> tableNames() {
            return Set.of();
        }

        @Override
        public boolean defaultCollationIsInexact() {
            return false;
        }

        @Override
        public List<String> nondeterministicColumns() {
            return List.of();
        }
    }
}
