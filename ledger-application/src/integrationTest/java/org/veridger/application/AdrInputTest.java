// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdrScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.PageModel;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AdrReadService.ListQuery;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrSaveCommand.LinkInput;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;

/**
 * ADR-41 to ADR-43: the input of a decision record write that is refused before anything is written (each refusal names its
 * path and reason), a number the counter would issue twice (an integrity failure), the inputs of the reads that fall back to
 * a default, and the inputs of the console.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AdrInputTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("token:owner");
    private static final String ACCEPTED_TITLE = "A";

    /** A command with every field null but the key and the reason. */
    private record Cmd(@Nullable String id, @Nullable Long version, @Nullable String project, @Nullable String title,
            @Nullable String owner, @Nullable String status, @Nullable List<@Nullable String> supersedes,
            @Nullable String supersededBy, @Nullable List<@Nullable LinkInput> links) {

        AdrSaveCommand command() {
            return new AdrSaveCommand(Scenario.uuid(), id, version, project, title, null, null, null, null, owner, null,
                    status, supersedes, supersededBy, links, Scenario.REASON);
        }
    }

    private static ValidationException invalid(Scenario s, Cmd cmd) {
        ValidationException thrown = catchThrowableOfType(ValidationException.class,
                () -> s.bean(AdrService.class).save(Scenario.AUTHOR, cmd.command()));
        assertThat(thrown).as("the call is refused as invalid").isNotNull();
        return thrown;
    }

    private static void assertInvalid(Scenario s, Cmd cmd, String path, ValidationReason reason) {
        ValidationException thrown = invalid(s, cmd);
        assertThat(thrown.issues().getFirst().path()).isEqualTo(path);
        assertThat(thrown.issues().getFirst().reason()).isEqualTo(reason);
    }

    private static AdrResult accepted(Scenario s) {
        return s.bean(AdrService.class).save(Scenario.AUTHOR,
                new Cmd(null, null, s.projectId(), ACCEPTED_TITLE, null, "ACCEPTED", null, null, null).command());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9570")
    @Test
    @DisplayName("an id of a decision record call that shows nothing is a missing one, and one with a control character is refused")
    void idsFollowTheRuleOfVisibleText(Scenario s) {
        String filler = Character.toString(0x3164);
        assertInvalid(s, new Cmd(null, null, filler, "T", null, null, null, null, null), "project_id", ValidationReason.REQUIRED);
        assertInvalid(s, new Cmd("\t", null, s.projectId(), "T", null, null, null, null, null), "id",
                ValidationReason.CONTAINS_CONTROL_CHAR);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", "\t", null, null, null, null), "owner_actor_id",
                ValidationReason.CONTAINS_CONTROL_CHAR);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", null, null, null, "\t", null), "superseded_by",
                ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(s.bean(AdrService.class).save(Scenario.AUTHOR,
                new Cmd(filler, null, s.projectId(), "T", null, null, null, filler, null).command()).id()).isNotEmpty();
    }

    private static List<String> tooManySupersedes(String value) {
        return new ArrayList<>(Collections.nCopies(AdrSaveCommand.MAX_SUPERSEDES + 1, value));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7986")
    @Test
    @DisplayName("ADR-41: a create without a project, a version without an id, a change without or with a negative version, too many or repeated records to supersede, the record itself, a malformed or missing entry, too many links and a link without kind, id or entry are refused with the path and reason, and nothing is written")
    void theInputIsCheckedFirst(Scenario s) {
        AdrResult a = accepted(s);
        String self = a.id();
        long before = s.bean(AdrRepository.class).count(new AdrRepository.Filter(ProjectId.of(s.projectId()), Set.of(),
                null));

        assertInvalid(s, new Cmd(null, null, null, "T", null, null, null, null, null), "project_id", ValidationReason.REQUIRED);
        assertInvalid(s, new Cmd(null, null, " ", "T", null, null, null, null, null), "project_id", ValidationReason.REQUIRED);
        assertInvalid(s, new Cmd(null, 3L, s.projectId(), "T", null, null, null, null, null), "id",
                ValidationReason.REQUIRED_TO_EDIT);
        assertInvalid(s, new Cmd(" ", 3L, s.projectId(), "T", null, null, null, null, null), "id",
                ValidationReason.REQUIRED_TO_EDIT);
        assertInvalid(s, new Cmd(self, null, null, null, null, "DEPRECATED", null, null, null), "expected_version",
                ValidationReason.REQUIRED_TO_EDIT);
        assertInvalid(s, new Cmd(self, -1L, null, null, null, "DEPRECATED", null, null, null), "expected_version",
                ValidationReason.MUST_NOT_BE_NEGATIVE);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", null, "ACCEPTED",
                tooManySupersedes(self), null, null), "supersedes", ValidationReason.MUST_HOLD_ITEMS);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", null, "ACCEPTED", List.of(self, self), null, null),
                "supersedes", ValidationReason.MUST_DIFFER_FROM);
        assertInvalid(s, new Cmd(self, 2L, null, null, null, null, List.of(self), null, null), "supersedes",
                ValidationReason.MUST_DIFFER_FROM);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", null, "ACCEPTED", List.of("nope"), null, null),
                "adr_id", ValidationReason.ADR_ID_FORMAT);
        assertInvalid(s, new Cmd(null, null, s.projectId(), "T", null, "ACCEPTED", Collections.singletonList(null), null,
                null), "adr_id", ValidationReason.ADR_ID_FORMAT);
        List<LinkInput> tooMany = new ArrayList<>();
        for (int i = 0; i <= AdrSaveCommand.MAX_LINKS; i++) {
            tooMany.add(new LinkInput("milestone", "M" + i, null));
        }
        assertInvalid(s, new Cmd(self, 2L, null, null, null, null, null, null, tooMany), "links",
                ValidationReason.MUST_HOLD_ITEMS);
        for (List<LinkInput> bad : List.of(Collections.singletonList((LinkInput) null), List.of(new LinkInput(null, "M", null)),
                List.of(new LinkInput("milestone", null, null)), List.of(new LinkInput("milestone", " ", null)))) {
            assertInvalid(s, new Cmd(self, 2L, null, null, null, null, null, null, bad), "links", ValidationReason.REQUIRED);
        }

        assertThat(s.bean(AdrRepository.class).count(new AdrRepository.Filter(ProjectId.of(s.projectId()),
                Set.of(), null))).isEqualTo(before);
        assertThat(s.bean(AdrRepository.class).findById(AdrId.of(self)).orElseThrow().version()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7987")
    @Test
    @DisplayName("ADR-41: a blank project on a change, a blank superseded_by and an empty owner are no value: the change of the owner alone writes, and clears it; a record to supersede that does not exist is NOT_FOUND")
    void blankValuesAreNoValue(Scenario s) {
        AdrService adrs = s.bean(AdrService.class);
        AdrResult a = adrs.save(Scenario.AUTHOR, new Cmd(null, null, s.projectId(), "A", Scenario.AUTHOR, null, null, null,
                null).command());
        AdrResult cleared = adrs.save(Scenario.AUTHOR, new Cmd(a.id(), 1L, " ", null, "", null, null, " ", null).command());
        assertThat(cleared.version()).isEqualTo(2);
        assertThat(s.bean(AdrRepository.class).findById(AdrId.of(a.id())).orElseThrow().ownerActorId()).isNull();

        LedgerException missing = catchThrowableOfType(LedgerException.class, () -> adrs.save(Scenario.AUTHOR,
                new Cmd(null, null, s.projectId(), "B", null, "ACCEPTED", List.of(s.code() + "-ADR-9999"), null, null)
                        .command()));
        assertThat(missing.code()).isEqualTo(LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9571")
    @Test
    @DisplayName("ADR-42: a number the counter of the project would issue again (a record written with it before) is INTEGRITY_VIOLATION: no number is skipped, nothing is written and the counter stays")
    void aTakenNumberIsAnIntegrityFailure(Scenario s) {
        AdrRepository rows = s.bean(AdrRepository.class);
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        s.bean(TransactionTemplate.class).executeWithoutResult(_ -> rows.insert(
                new Adr(AdrId.of(ProjectCode.of(s.code()), 1), ProjectId.of(s.projectId()), "Taken",
                        AdrStatus.PROPOSED, null, null, null, null, null, null, null, null, 1, now, now,
                        Scenario.AUTHOR)));

        long history = s.historyCount();

        LedgerException behind = catchThrowableOfType(LedgerException.class, () -> s.bean(AdrService.class).save(
                Scenario.AUTHOR, new Cmd(null, null, s.projectId(), "Next", null, null, null, null, null).command()));

        assertThat(behind).as("the create is refused").isNotNull();
        assertThat(behind.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
        assertThat(behind.args().getFirst()).contains("adr " + s.code() + "-ADR-0001", "counter of project " + s.code());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM adr WHERE project_id = ?").param(s.projectId()).query(Long.class).single()).isEqualTo(1);
        assertThat(rows.findById(AdrId.of(ProjectCode.of(s.code()), 1)).orElseThrow().title()).isEqualTo("Taken");
        assertThat(s.historyCount()).isEqualTo(history);
        assertThat(s.ctx().jdbc().sql("SELECT next_adr_no FROM project WHERE id = ?").param(s.projectId()).query(Long.class).single()).as("the number is given back")
                .isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7988")
    @Test
    @DisplayName("ADR-43: the list takes 'valid' in any case as the default, refuses no project and a text over the limit; the console refuses a blank target; the operation key a decision sent is kept for the decision and for the page of its refusal")
    void readsAndConsoleDefaults(Scenario s) {
        AdrResult a = accepted(s);
        AdrReadService reads = s.bean(AdrReadService.class);
        assertThat(reads.list(new ListQuery(s.projectId(), " Valid ", null, null, null)).items())
                .extracting(AdrReadService.AdrItem::id).contains(a.id());
        assertThat(reads.list(new ListQuery(s.projectId(), " ", ACCEPTED_TITLE, null, null)).items())
                .extracting(AdrReadService.AdrItem::id).contains(a.id());
        assertThat(catchThrowableOfType(ValidationException.class,
                () -> reads.list(new ListQuery(null, null, null, null, null))).issues().getFirst().path()).isEqualTo("project");
        assertThat(catchThrowableOfType(ValidationException.class,
                () -> reads.list(new ListQuery(" ", null, null, null, null))).issues().getFirst().path()).isEqualTo("project");
        assertThat(catchThrowableOfType(ValidationException.class, () -> reads.list(new ListQuery(s.projectId(), null,
                "x".repeat(301), null, null))).issues().getFirst().path()).isEqualTo("query");

        AdrService adrs = s.bean(AdrService.class);
        for (@Nullable String to : new @Nullable String[] {null, " "}) {
            assertThat(catchThrowableOfType(ValidationException.class, () -> adrs.change(OWNER, Scenario.uuid(), a.id(), 2L,
                    to, Scenario.REASON)).issues().getFirst().path()).isEqualTo("to");
        }

        AdrScreens screens = s.bean(AdrScreens.class);
        AtomicReference<@Nullable Supplier<PageModel>> shown = new AtomicReference<>();
        // a key the page sent is kept, for the decision and for the page of its refusal
        String key = Scenario.uuid();
        screens.changeStatus(OWNER, new StatusForm(HistoryEntity.ADR, a.id(), 2L, "DEPRECATED", Scenario.REASON, key),
                shown::set);
        assertThat(s.bean(AdrRepository.class).findById(AdrId.of(a.id())).orElseThrow().status())
                .isEqualTo(AdrStatus.DEPRECATED);
        PageModel refused = java.util.Objects.requireNonNull(shown.get()).get();
        assertThat(refused.attributes()).containsEntry("statusFormFailed", true)
                .containsEntry("statusOperationKey", key);
    }
}
