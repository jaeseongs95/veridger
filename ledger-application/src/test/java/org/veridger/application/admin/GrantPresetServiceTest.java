// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantPresetService.UpdateCommand;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.testing.TestOwners;

@LedgerServiceTest
class GrantPresetServiceTest {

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
        List<String> ops = jdbc.sql("SELECT operation FROM owner_audit WHERE subject = :id ORDER BY id")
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

    @Test
    @DisplayName("Validation rejects blank/oversized/control-char text, empty/bundled/unknown scopes, out-of-range expiry, and enforces 50-preset limit")
    void validationAndLimitBoundaries(Scenario s) {
        GrantPresetService presets = s.bean(GrantPresetService.class);

        assertThatThrownBy(() -> presets.create(null, TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.update(null, TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.delete(null, TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("  ", null, List.of("read"), null), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("a".repeat(81), null, List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        // 80 chars of U+0130 expand to 160 chars under Locale.ROOT lowercasing (> 120-char name_key column)
        assertThatThrownBy(() -> presets.create(new CreateCommand("\u0130".repeat(80), null, List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("bad\nname", null, List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", "d".repeat(241), List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", "bad\u0007desc", List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", null, List.of(), null), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", null, List.of("issue"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", null, List.of("read"), 0), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.create(new CreateCommand("valid", null, List.of("read"), 3651),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.update(new UpdateCommand(" ", 1L, "x", null, List.of("read"), null),
                TestOwners.OWNER)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> presets.delete(new DeleteCommand("", 1L), TestOwners.OWNER))
                .isInstanceOf(ValidationException.class);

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
}
