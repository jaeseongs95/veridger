// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.value.Sha256;

/**
 * Previously released SHA-256 digests (LF-normalized) accepted for specific migration files that were edited after their
 * release: comments only, after 17.0.2; and in V80 and V81, after 18.3.1, a statement that read far more rows than it needed,
 * replaced by one that leaves the same data, so a database that ran the earlier one does not run the file again. Only the exact
 * {@code (version, fileName, digest)} tuples listed here are accepted alongside the file's current digest; every other digest is
 * still rejected with {@code SCHEMA_DIGEST_MISMATCH}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class PriorMigrationDigests {

    private record MigrationKey(int version, String fileName) {
    }

    private static final Map<MigrationKey, Set<Sha256>> PRIOR_DIGESTS = Map.ofEntries(
            Map.entry(new MigrationKey(6, "V6__driver_audit_key.sql"),
                    Set.of(Sha256.of("5e55742f11b7d38168aa65390d7ef35392495c518e9f5e4053c2d86d1320cb2c"))),
            Map.entry(new MigrationKey(31, "V31__admin_sessions.sql"),
                    Set.of(Sha256.of("3401dcd4a1d8d0f5422a89dfdc6d1f6c39b9c0ed0fae84e240cd78a2ca3dad57"))),
            Map.entry(new MigrationKey(34, "V34__admin_session_sign_in_binding.sql"),
                    Set.of(Sha256.of("a0f453df099dc1bc565d766a8f1ef359180e44529b5f8e96e7785af2e60fb03d"))),
            Map.entry(new MigrationKey(36, "V36__milestone_order_and_criterion_keys.sql"),
                    Set.of(Sha256.of("027f1ac443c89dabeeeb31e890c4fb923d01e1979ce299b7f8ac01074a8639c8"))),
            Map.entry(new MigrationKey(37, "V37__architecture_decision_records.sql"),
                    Set.of(Sha256.of("bec1184a7a4a209768b5c656850b40e62ad47466cd51b70f41b4bfc8cd94d22d"))),
            Map.entry(new MigrationKey(38, "V38__verification_records.sql"),
                    Set.of(Sha256.of("173621fae0b49ae5234fca608a9bf4d4510d56551877540c1d8bc96353e2b8fb"))),
            Map.entry(new MigrationKey(39, "V39__criterion_version_link_archive.sql"),
                    Set.of(Sha256.of("99330d39cce6ba98230e5f2737823ede9285c11bc0d326d205842a2de51144b7"))),
            Map.entry(new MigrationKey(41, "V41__oauth_client_edit_audit.sql"),
                    Set.of(Sha256.of("f9cb3da2431d3ef563652754928c8e6540233cc1383c90adb77ca35e0409b177"))),
            Map.entry(new MigrationKey(42, "V42__oauth_token_policy.sql"),
                    Set.of(Sha256.of("5746ed52af2db85cd2ea51800d738865ce8d534a163ac198205b560eac0902f7"))),
            Map.entry(new MigrationKey(43, "V43__code_attr_project_attr.sql"),
                    Set.of(Sha256.of("e63b0dd230df271cb0176503b42961b2b2fc4f64adeaa263ea7c3ad729535b76"))),
            Map.entry(new MigrationKey(44, "V44__test_catalog.sql"),
                    Set.of(Sha256.of("2dbd2e3050791d38f6307519618eff56493fb852d679a745511da6416c270cde"))),
            Map.entry(new MigrationKey(80, "V80__test_links.sql"),
                    Set.of(Sha256.of("3b09dd0e179bee35d9af897bca35d262c97c6e7cebda2cf552c1d1be8aa2f2ae"))),
            Map.entry(new MigrationKey(81, "V81__skips_move_no_state.sql"),
                    Set.of(Sha256.of("bc54524960889a49dec6c60c0cb2977a2cafba45d9bca5216cd33b658d14f814"))));

    /**
     * Returns {@code true} when {@code appliedDigest} matches {@code file.digest()} or an allowlisted earlier digest for
     * the same {@code (version, fileName)}.
     */
    static boolean isAccepted(MigrationFile file, Sha256 appliedDigest) {
        if (Objects.equals(file.digest(), appliedDigest)) {
            return true;
        }
        Set<Sha256> prior = PRIOR_DIGESTS.get(new MigrationKey(file.version(), file.fileName()));
        return prior != null && prior.contains(appliedDigest);
    }
}
