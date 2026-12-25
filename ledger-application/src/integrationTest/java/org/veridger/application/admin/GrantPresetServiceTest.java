// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantPresetService.UpdateCommand;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.testing.TestOwners;

@VeridgerKind("INT")
@LedgerServiceTest
class GrantPresetServiceTest {

    /** U+0130, a capital I with a dot: one character that is two in lower case ({@code Locale.ROOT}). */
    private static final String GROWS_IN_LOWER_CASE = Character.toString(0x0130);

    /** U+3164, the filler of Hangul: a letter by its category that shows nothing. */
    private static final String HANGUL_FILLER = Character.toString(0x3164);

    /** The call is refused with exactly one issue of {@code path}, {@code reason} and {@code reasonArgs}. */
    private static void refused(ThrowingCallable call, String path, ValidationReason reason, String... reasonArgs) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.issues()).hasSize(1);
            assertThat(e.issues().getFirst().path()).isEqualTo(path);
            assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
            assertThat(e.issues().getFirst().reasonArgs()).containsExactly(reasonArgs);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8851")
    @Test
    @DisplayName("Create, list, update, delete presets with audit rows, copy-on-apply isolation, version lock, and missing ID handling")
    void fullLifecycleAndInvariants(Scenario s) {
        GrantPresetService presets = s.bean(GrantPresetService.class);
        GrantService grants = s.bean(GrantService.class);
        JdbcClient jdbc = s.ctx().jdbc();

        grants.grant(new GrantCommand("claude:preset-isolation", s.projectId(),
                List.of("read", "issue_create"), null, "existing grant"), TestOwners.OWNER);

        GrantPreset created = presets.create(new CreateCommand("  구현 에이전트  ", "  표준 구현용  ",
                List.of("read", "issue_create", "task_update"), 30), TestOwners.OWNER);
        assertThat(created.name()).isEqualTo("구현 에이전트");
        assertThat(created.description()).isEqualTo("표준 구현용");
        assertThat(created.defaultExpiryDays()).isEqualTo(30);
        assertThat(created.version()).isEqualTo(1L);
        assertThat(created.scopes()).containsExactly(Scope.READ, Scope.ISSUE_CREATE, Scope.TASK_UPDATE);
        assertThat(presets.list()).extracting(GrantPreset::id).contains(created.id());

        // Case & whitespace duplicate rejected
        assertThatThrownBy(() -> presets.create(new CreateCommand("구현   에이전트", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // Update with stale version fails VERSION_CONFLICT
        assertThatThrownBy(() -> presets.update(new UpdateCommand(created.id(), 99L, "구현 v2", null,
                List.of("read"), null), TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // Update succeeds and increments version without modifying existing session_grant
        GrantPreset updated = presets.update(new UpdateCommand(created.id(), 1L, "구현 에이전트 v2", "",
                List.of("read", "verify"), 14), TestOwners.OWNER);
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.description()).isNull();
        assertThat(updated.defaultExpiryDays()).isEqualTo(14);
        assertThat(updated.scopes()).containsExactly(Scope.READ, Scope.VERIFY);

        // Delete with stale version fails, matching version deletes, existing session_grant untouched
        assertThatThrownBy(() -> presets.delete(new DeleteCommand(created.id(), 1L), TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // Update colliding with another preset's normalized name fails DUPLICATE_KEY
        GrantPreset other = presets.create(new CreateCommand("검수 에이전트", null, List.of("read"), null),
                TestOwners.OWNER);
        try {
            assertThat(other.defaultExpiryDays()).isNull();
            assertThatThrownBy(() -> presets.update(new UpdateCommand(created.id(), 2L, "검수   에이전트", null,
                    List.of("read"), null), TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
        } finally {
            presets.delete(new DeleteCommand(other.id(), other.version()), TestOwners.OWNER);
        }

        presets.delete(new DeleteCommand(created.id(), 2L), TestOwners.OWNER);
        assertThat(presets.list()).noneMatch(p -> p.id().equals(created.id()));

        // Existing session_grant remains intact (copy-on-apply)
        assertThat(jdbc.sql("SELECT COUNT(*) FROM session_grant WHERE author_id = 'claude:preset-isolation' "
                + "AND revoked_at IS NULL").query(Integer.class).single()).isEqualTo(2);

        // Audit trail recorded all 3 actions
        List<@Nullable String> ops = jdbc.sql("SELECT operation FROM owner_audit WHERE subject = :id ORDER BY id")
                .param("id", created.id()).query(String.class).list();
        assertThat(ops).containsExactly(
                OwnerAction.GRANT_PRESET_ADD.name(),
                OwnerAction.GRANT_PRESET_EDIT.name(),
                OwnerAction.GRANT_PRESET_DEL.name());

        // Missing ID returns NOT_FOUND
        assertThatThrownBy(() -> presets.update(new UpdateCommand("no-such-id", 1L, "X", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
        assertThatThrownBy(() -> presets.delete(new DeleteCommand("no-such-id", 1L), TestOwners.OWNER))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8852")
    @Test
    @DisplayName("Validation rejects blank/oversized/control-char text, empty/bundled/unknown scopes, out-of-range expiry, and enforces 50-preset limit")
    void validationAndLimitBoundaries(Scenario s) {
        GrantPresetService presets = s.bean(GrantPresetService.class);

        refused(() -> presets.create(null, TestOwners.OWNER), "name", ValidationReason.REQUIRED);
        refused(() -> presets.update(null, TestOwners.OWNER), "presetId", ValidationReason.REQUIRED);
        refused(() -> presets.delete(null, TestOwners.OWNER), "presetId", ValidationReason.REQUIRED);
        refused(() -> presets.create(new CreateCommand("  ", null, List.of("read"), null), TestOwners.OWNER),
                "name", ValidationReason.REQUIRED);
        refused(() -> presets.create(new CreateCommand("a".repeat(81), null, List.of("read"), null), TestOwners.OWNER),
                "name", ValidationReason.MUST_BE_AT_MOST_CHARS, "80");
        // 80 chars of U+0130 expand to 160 chars under Locale.ROOT lowercasing (> 120-char name_key column)
        refused(() -> presets.create(new CreateCommand(GROWS_IN_LOWER_CASE.repeat(80), null, List.of("read"), null),
                TestOwners.OWNER),
                "name", ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(GrantPreset.NAME_KEY_MAX));
        // a lone control character is refused as such, never trimmed into a blank name or a silently absent description
        refused(() -> presets.create(new CreateCommand("\t", null, List.of("read"), null), TestOwners.OWNER),
                "name", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refused(() -> presets.create(new CreateCommand("\u000B", null, List.of("read"), null), TestOwners.OWNER),
                "name", ValidationReason.CONTAINS_CONTROL_CHAR, "U+000B");
        refused(() -> presets.create(new CreateCommand("Agent\n", null, List.of("read"), null), TestOwners.OWNER),
                "name", ValidationReason.CONTAINS_CONTROL_CHAR, "U+000A");
        refused(() -> presets.create(new CreateCommand("valid", "\t", List.of("read"), null), TestOwners.OWNER),
                "description", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refused(() -> presets.create(new CreateCommand(HANGUL_FILLER.repeat(2), null, List.of("read"), null),
                TestOwners.OWNER),
                "name", ValidationReason.REQUIRED);
        assertThatThrownBy(() -> presets.create(new CreateCommand("bad\nname", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+000A");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("Impl\tAgent", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+0009");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("Impl\u200BAgent", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+200B");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("\u202EAdmin", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+202E");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("\uFEFFAdmin", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+FEFF");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("Line\u2028Break", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+2028");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("\u00A0\u3000", null, List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("name");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        refused(() -> presets.create(new CreateCommand("valid", "d".repeat(241), List.of("read"), null), TestOwners.OWNER),
                "description", ValidationReason.MUST_BE_AT_MOST_CHARS, "240");
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", "bad\u0007desc", List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("description");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+0007");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", "hidden\u200Bdesc", List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("description");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+200B");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", "bidi\u202Edesc", List.of("read"), null),
                TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("description");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                    assertThat(e.issues().getFirst().reasonArgs()).containsExactly("U+202E");
                });
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", null, List.of(), null), TestOwners.OWNER))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("scopes");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_NAME_A_SCOPE);
                });
        refused(() -> presets.create(new CreateCommand("valid", null, List.of("issue"), null), TestOwners.OWNER),
                "scopes", ValidationReason.UNKNOWN_VALUE, "issue");
        refused(() -> presets.create(new CreateCommand("valid", null, List.of("read"), 0), TestOwners.OWNER),
                "defaultExpiryDays", ValidationReason.OUT_OF_RANGE, "1", "3650");
        refused(() -> presets.create(new CreateCommand("valid", null, List.of("read"), 3651), TestOwners.OWNER),
                "defaultExpiryDays", ValidationReason.OUT_OF_RANGE, "1", "3650");
        refused(() -> presets.update(new UpdateCommand(" ", 1L, "x", null, List.of("read"), null), TestOwners.OWNER),
                "presetId", ValidationReason.REQUIRED);
        refused(() -> presets.delete(new DeleteCommand("", 1L), TestOwners.OWNER), "presetId", ValidationReason.REQUIRED);

        // lengths count code points: 80 astral characters are a valid name, 240 a valid description
        String astral = "\uD83D\uDE80";
        GrantPreset wide = presets.create(new CreateCommand(astral.repeat(GrantPreset.NAME_MAX),
                astral.repeat(GrantPreset.DESCRIPTION_MAX), List.of("read"), null), TestOwners.OWNER);
        try {
            assertThat(wide.name()).isEqualTo(astral.repeat(GrantPreset.NAME_MAX));
            assertThat(wide.description()).isEqualTo(astral.repeat(GrantPreset.DESCRIPTION_MAX));
        } finally {
            presets.delete(new DeleteCommand(wide.id(), wide.version()), TestOwners.OWNER);
        }

        // Fill to MAX_PRESETS (50) and verify 51st raises GRANT_PRESET_LIMIT, then clean up in finally
        List<GrantPreset> createdInTest = new ArrayList<>();
        try {
            int existing = presets.list().size();
            for (int i = existing; i < GrantPreset.MAX_PRESETS; i++) {
                createdInTest.add(presets.create(
                        new CreateCommand("PresetLimitTest #" + i, null, List.of("read"), 7), TestOwners.OWNER));
            }
            assertThatThrownBy(() -> presets.create(new CreateCommand("Preset Overflow", null, List.of("read"), null),
                    TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.GRANT_PRESET_LIMIT));
        } finally {
            for (GrantPreset p : createdInTest) {
                presets.delete(new DeleteCommand(p.id(), p.version()), TestOwners.OWNER);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8853")
    @Test
    @DisplayName("Unicode NFC normalization and fullwidth/NBSP whitespace collapsing prevent visually identical duplicate presets")
    void unicodeNfcAndWhitespaceDeduplication(Scenario s) {
        GrantPresetService presets = s.bean(GrantPresetService.class);
        String nfdName = Normalizer.normalize("구현 에이전트 유니코드", Normalizer.Form.NFD);
        GrantPreset created = presets.create(new CreateCommand(nfdName, "\u00A0\u3000", List.of("read"), null),
                TestOwners.OWNER);
        try {
            // Stored in canonical NFC; NBSP/fullwidth-only description normalized to null
            assertThat(created.name()).isEqualTo("구현 에이전트 유니코드");
            assertThat(created.description()).isNull();

            // NFC duplicate rejected
            assertThatThrownBy(() -> presets.create(new CreateCommand("구현 에이전트 유니코드", null, List.of("read"), null),
                    TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

            // Fullwidth space (U+3000) duplicate rejected
            assertThatThrownBy(() -> presets.create(new CreateCommand("구현\u3000에이전트\u3000유니코드", null,
                    List.of("read"), null), TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

            // Non-breaking space (U+00A0) duplicate rejected
            assertThatThrownBy(() -> presets.create(new CreateCommand("\u00A0구현\u00A0에이전트 유니코드\u00A0", null,
                    List.of("read"), null), TestOwners.OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
        } finally {
            presets.delete(new DeleteCommand(created.id(), created.version()), TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10024")
    @Test
    @DisplayName("A name that differs only in its case or in full-width letters is the same name, on a create and on a rename")
    void compatibilityFormsOfANameAreOneName(Scenario s) {
        GrantPresetService presets = s.bean(GrantPresetService.class);
        GrantPreset wide = presets.create(new CreateCommand("ＷＩＤＥ Agent", null, List.of("read"), null), TestOwners.OWNER);
        try {
            GrantPreset other = presets.create(new CreateCommand("Narrow Agent", null, List.of("read"), null), TestOwners.OWNER);
            try {
                assertThatThrownBy(() -> presets.create(new CreateCommand("wide agent", null, List.of("read"), null),
                        TestOwners.OWNER)).isInstanceOfSatisfying(ConflictException.class,
                                e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
                assertThatThrownBy(() -> presets.update(new UpdateCommand(other.id(), other.version(), "WIDE AGENT", null,
                        List.of("read"), null), TestOwners.OWNER)).isInstanceOfSatisfying(ConflictException.class,
                                e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
                assertThat(presets.list()).filteredOn(p -> p.id().equals(other.id())).singleElement()
                        .satisfies(kept -> assertThat(kept.name()).isEqualTo("Narrow Agent"));
            } finally {
                presets.delete(new DeleteCommand(other.id(), other.version()), TestOwners.OWNER);
            }
        } finally {
            presets.delete(new DeleteCommand(wide.id(), wide.version()), TestOwners.OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8854")
    @Test
    @DisplayName("Of two changes of the presets at the same time the second waits for the first and is decided by what it left: a name it took is DUPLICATE_KEY, an edit or a delete of the version before it is VERSION_CONFLICT, and a preset after the 50th is GRANT_PRESET_LIMIT")
    void theSecondOfTwoChangesIsDecidedByWhatTheFirstLeft(Scenario s) throws Exception {
        GrantPresetService presets = s.bean(GrantPresetService.class);
        try {
            HeldTransaction<GrantPreset> naming = HeldTransaction.start(s.ctx(), () -> named(presets, "Met agent"));
            assertThat(naming.commitBefore(() -> Expect.outcome(() -> named(presets, "met   AGENT"))))
                    .contains(ConflictCode.DUPLICATE_KEY);
            String id = naming.release().id();

            HeldTransaction<GrantPreset> editing = HeldTransaction.start(s.ctx(), () -> renamed(presets, id, 1L, "Met first"));
            assertThat(editing.commitBefore(() -> Expect.outcome(() -> renamed(presets, id, 1L, "Met second"))))
                    .contains(ConflictCode.VERSION_CONFLICT);
            HeldTransaction<GrantPreset> beforeDelete = HeldTransaction.start(s.ctx(),
                    () -> renamed(presets, id, 2L, "Met third"));
            assertThat(beforeDelete.commitBefore(() -> Expect.outcome(
                    () -> presets.delete(new DeleteCommand(id, 2L), TestOwners.OWNER)))).contains(ConflictCode.VERSION_CONFLICT);
            assertThat(presets.list()).filteredOn(p -> p.id().equals(id)).extracting(GrantPreset::name)
                    .containsExactly("Met third");

            for (int count = presets.list().size(); count < 49; count++) {
                named(presets, "Met " + count);
            }
            HeldTransaction<GrantPreset> lastPlace = HeldTransaction.start(s.ctx(), () -> named(presets, "Met 50th"));
            assertThat(lastPlace.commitBefore(() -> Expect.outcome(() -> named(presets, "Met 51st"))))
                    .contains(ConflictCode.GRANT_PRESET_LIMIT);
            assertThat(presets.list()).hasSize(50);
        } finally {
            presets.list().stream().filter(p -> p.name().startsWith("Met "))
                    .forEach(p -> presets.delete(new DeleteCommand(p.id(), p.version()), TestOwners.OWNER));
        }
    }

    private static GrantPreset named(GrantPresetService presets, String name) {
        return presets.create(new CreateCommand(name, null, List.of("read"), null), TestOwners.OWNER);
    }

    private static GrantPreset renamed(GrantPresetService presets, String id, long version, String name) {
        return presets.update(new UpdateCommand(id, version, name, null, List.of("read"), null), TestOwners.OWNER);
    }
}
