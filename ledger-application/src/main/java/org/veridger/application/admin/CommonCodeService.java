// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeAttributes;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The extensible code lists. A code is added or updated (names, descriptions, order, state, attributes); it is never deleted
 * or renamed, because rows keep pointing at it, and there is no method that could. A change bumps the code
 * revision in the same transaction so other processes notice; setting a code to what it already is changes
 * nothing and does not bump. A code is created in one place only (read first; the insert at the same moment as another call
 * ends with the translated unique-key error) and changed by an update that is conditional on the version of the row that was
 * read. The transaction is the one of the service method (principle 4.4): no nested write, no retry.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class CommonCodeService {

    /** The default position of a code that has none. */
    public static final int DEFAULT_SORT_ORDER = 100;

    /**
     * A code to set; the English texts fall back to the Korean ones, the state to ACTIVE. The direction ({@code GIVEN} or
     * {@code CANONICAL}, see {@link CodeDirection}) is only for a code of the group RELATION_KIND; without one a new code is
     * CANONICAL and an existing code keeps its direction. {@code attributes} are the values of {@code atrb01} ..
     * {@code atrb10} in slot order (fewer than ten leave the rest out): {@code null} keeps the slot of an existing code, a blank
     * value clears it; without the list every slot is kept. The slots that the group declares are checked by their format.
     */
    public record CodeCommand(@Nullable String group, @Nullable String code, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String descriptionKo, @Nullable String descriptionEn, @Nullable Integer sortOrder,
            @Nullable String state, @Nullable String direction,
            @Nullable List<@Nullable String> attributes) {

        public CodeCommand {
            if (attributes != null && attributes.size() > CodeAttributeSlot.SLOTS) {
                throw ValidationException.invalid("attributes", ValidationReason.MUST_HOLD_ITEMS, "0",
                        Integer.toString(CodeAttributeSlot.SLOTS));
            }
            // a null element is a value here (it keeps its slot), which List.copyOf refuses
            attributes = attributes == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(attributes));
        }

        /** A command that does not name attributes. */
        public static CodeCommand of(@Nullable String group, @Nullable String code, @Nullable String nameKo, @Nullable String nameEn,
                @Nullable String descriptionKo, @Nullable String descriptionEn, @Nullable Integer sortOrder,
                @Nullable String state, @Nullable String direction) {
            return new CodeCommand(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction, null);
        }

        /** A command that does not name a direction. */
        public static CodeCommand of(@Nullable String group, @Nullable String code, @Nullable String nameKo, @Nullable String nameEn,
                @Nullable String descriptionKo, @Nullable String descriptionEn, @Nullable Integer sortOrder,
                @Nullable String state) {
            return new CodeCommand(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, null, null);
        }
    }

    /** The version of the row of a code that was just added. */
    private static final long FIRST_VERSION = 0L;

    /** The code as stored, the version of its row (what the next change of it names) and the revision after the call. */
    public record CodeResult(CommonCode code, long version, long revision) {
    }

    /** A code with the version of its row: what a caller that changes it later hands back. */
    public record ListedCode(CommonCode code, long version) {
    }

    private final CommonCodeRepository codes;
    private final CodeRevisionRepository revision;
    private final OwnerAuditWriter audit;
    private final LinkRepository links;
    private final ProjectAttrRepository projectAttrs;

    /** What the owner confirmed in the form: that a retired code becomes active, and that an operational attribute changes. */
    public record Confirmations(boolean reactivation, boolean impact) {

        static final Confirmations ALL = new Confirmations(true, true);
    }

    /**
     * Sets the code and, when that changes anything, records who did it in the owner's audit trail. A code that does not exist
     * is created ({@link #create}, the one place that creates a row); a code that exists is changed by an update that is
     * conditional on the version that was read, so a change that another action made in between is never overwritten: the
     * lost race is a VERSION_CONFLICT. When two actions create the same new code at the same time, the primary key decides and
     * the one that loses it ends with DUPLICATE_KEY.
     *
     * @throws ConflictException VERSION_CONFLICT (args: {@code common_code}, {@code <group>/<code>}, the version that was
     *         read, the version now) when the code was changed by another action after this one read it; DUPLICATE_KEY when
     *         another action created the code at the same moment
     */
    public CodeResult set(CodeCommand command, OwnerIdentity actor) {
        CodeGroup group = Tokens.parse("group", command.group(), CodeGroup.values());
        CodeValue code = codeOf(group, command);
        return write(codes.findVersioned(group, code).orElse(null), command, group, code, Confirmations.ALL, actor);
    }

    /**
     * As {@link #set(CodeCommand, OwnerIdentity)} for a form that a page filled: {@code version} is the version of the code that
     * the page showed, or null when the form adds a code. Reactivating an {@code INACTIVE} code and changing a declared
     * operational attribute slot of an existing code need their confirmation.
     *
     * @throws ConflictException VERSION_CONFLICT when the code was changed after the page showed it; DUPLICATE_KEY when a form
     *         that adds a code names one that exists
     * @throws LookupException NOT_FOUND when {@code version} is given for a code that does not exist
     */
    public CodeResult set(CodeCommand command, @Nullable Long version, Confirmations confirmed, OwnerIdentity actor) {
        CodeGroup group = Tokens.parse("group", command.group(), CodeGroup.values());
        CodeValue code = codeOf(group, command);
        String subject = group.name() + "/" + code.value();
        VersionedCode existing = codes.findVersioned(group, code).orElse(null);
        if (version == null && existing != null) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("common_code", subject));
        }
        if (version != null && existing == null) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("common_code", subject));
        }
        if (version != null && version != existing.version()) {
            throw Rows.versionConflict("common_code", subject, version, existing.version());
        }
        return write(existing, command, group, code, confirmed, actor);
    }

    /**
     * As {@link #set(CodeCommand, Long, Confirmations, OwnerIdentity)} for a caller that changes a code that exists: without the
     * version that it read, the change is refused and never taken for an addition.
     *
     * @throws ValidationException VALIDATION_FAILED on {@code version} when it is missing
     */
    public CodeResult change(CodeCommand command, @Nullable Long version, Confirmations confirmed, OwnerIdentity actor) {
        if (version == null) {
            throw ValidationException.invalid("version", ValidationReason.REQUIRED);
        }
        return set(command, version, confirmed, actor);
    }

    private CodeResult write(@Nullable VersionedCode existing, CodeCommand command, CodeGroup group, CodeValue code,
            Confirmations confirmed, OwnerIdentity actor) {
        CodeState state = stateOf(command);
        if (existing == null) {
            return create(command, group, code, state, actor);
        }
        if (!confirmed.reactivation() && existing.code().state() == CodeState.INACTIVE && state == CodeState.ACTIVE) {
            throw ValidationException.invalid("confirm_reactivation", ValidationReason.REQUIRED);
        }
        return change(existing, command, state, confirmed.impact(), actor);
    }

    /**
     * Adds the code when it does not exist, with the revision bump and the audit row of {@link #set}; a code that exists is left
     * exactly as it is (nothing is written, not even by a command that would not change it). The first setup of an installation
     * adds the codes of the seed through this, so it can never overwrite a code that the owner changed or retired. Two calls
     * that add the same new code at the same time add one row: the primary key decides, and the call that loses it ends with
     * the translated DUPLICATE_KEY (nothing is run again).
     *
     * @return the new code and the revision, or empty when the code exists
     * @throws ConflictException DUPLICATE_KEY when another call created the code at the same moment
     */
    public Optional<CodeResult> addIfAbsent(CodeCommand command, OwnerIdentity actor) {
        CodeGroup group = Tokens.parse("group", command.group(), CodeGroup.values());
        CodeValue code = codeOf(group, command);
        if (codes.findVersioned(group, code).isPresent()) {
            return Optional.empty();
        }
        return Optional.of(create(command, group, code, stateOf(command), actor));
    }

    /**
     * Adds every code of the list that does not exist yet ({@link #addIfAbsent} for each, with its revision bump and audit row),
     * in one transaction: the first setup of an installation seeds its codes through this, and a code that is invalid or a
     * database failure leaves none of the list behind. A code that exists is left as it is.
     *
     * @return how many codes were added
     */
    public int seed(List<CodeCommand> commands, OwnerIdentity actor) {
        int added = 0;
        for (CodeCommand command : commands) {
            if (addIfAbsent(command, actor).isPresent()) {
                added++;
            }
        }
        return added;
    }

    private static CodeState stateOf(CodeCommand command) {
        return VisibleText.isBlank("state", command.state()) ? CodeState.ACTIVE
                : Tokens.parse("state", command.state(), CodeState.values());
    }

    /** The code the command names; a kind of test cases is part of their ids, so its form is narrower than that of other codes. */
    private static CodeValue codeOf(CodeGroup group, CodeCommand command) {
        return CodeValue.of(group == CodeGroup.TEST_CASE_KIND ? TestCaseText.requiredKindCode(command.code(), "code")
                : command.code());
    }

    /**
     * The one place that creates a code: the insert, then the revision bump and the audit row, in the transaction of the
     * calling method (principle 4.4). The callers have read before and found no row; a creation at the very same moment as
     * another call is decided by the primary key: the call that loses it ends with the translated DUPLICATE_KEY, and the
     * transaction is rolled back with everything it wrote (the rare simultaneous first creation, accepted).
     */
    private CodeResult create(CodeCommand command, CodeGroup group, CodeValue code, CodeState state,
            OwnerIdentity actor) {
        if (group.closed()) {
            throw ValidationException.invalid("code", ValidationReason.CLOSED_CODE_GROUP, group.name());
        }
        String subject = group.name() + "/" + code.value();
        int sort = command.sortOrder() != null ? command.sortOrder() : DEFAULT_SORT_ORDER;
        CommonCode created = new CommonCode(group, code, command.nameKo(), command.nameEn(), command.descriptionKo(),
                command.descriptionEn(), sort, state, directionOf(command, CodeDirection.CANONICAL), AuthorId.OWNER,
                attributesOf(command, CodeAttributes.NONE).checkedFor(group));
        try {
            codes.insert(created);
        } catch (DuplicateKeyException duplicate) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY,
                    List.of("common_code", subject), duplicate);
        }
        revision.bump();
        audit.record(actor, OwnerAction.CODE_SET, subject,
                "added state=" + state.name() + attributeDetail(created.attributes().changedFrom(CodeAttributes.NONE)));
        return new CodeResult(created, FIRST_VERSION, revision.current());
    }

    /** Changes the code that exists, if that changes anything, by an update that is conditional on the version read. */
    private CodeResult change(VersionedCode row, CodeCommand command, CodeState state, boolean confirmImpact,
            OwnerIdentity actor) {
        CommonCode current = row.code();
        if (current.group().closed() && state != CodeState.ACTIVE) {
            throw ValidationException.invalid("state", ValidationReason.CLOSED_CODE_GROUP, current.group().name());
        }
        int sort = command.sortOrder() != null ? command.sortOrder() : current.sortOrder();
        CommonCode wanted = new CommonCode(current.group(), current.code(), command.nameKo(), command.nameEn(),
                command.descriptionKo(), command.descriptionEn(), sort, state,
                directionOf(command, current.direction()), current.createdBy(),
                checkedAttributes(command, current));
        if (Objects.equals(wanted, current)) {
            // the code is what the owner asked for already: nothing to write, no revision, no audit row
            return new CodeResult(wanted, row.version(), revision.current());
        }
        requireDirectionNotInUse(current, wanted);
        boolean operationalChanged = operationalAttributeChanged(current, wanted);
        long affected = 0L;
        if (operationalChanged) {
            affected = affectedProjects(current.group(), current.code());
            if (!confirmImpact) {
                throw new ValidationException(ValidationCode.VALIDATION_FAILED, List.of("confirm_impact"),
                        List.of(new ValidationIssue("confirm_impact", ValidationReason.REQUIRED,
                                List.of(Long.toString(affected)), List.of())),
                        Map.of("affectedProjects", List.of(Long.toString(affected))), null);
            }
        }
        String subject = current.group().name() + "/" + current.code().value();
        if (!codes.update(wanted, row.version())) {
            // another action changed the code after it was read: not overwritten, the owner decides again
            long now = codes.findVersioned(current.group(), current.code()).map(VersionedCode::version)
                    .orElseThrow(() -> vanished(current.group(), current.code()));
            throw new ConflictException(ConflictCode.VERSION_CONFLICT,
                    List.of("common_code", subject, Long.toString(row.version()), Long.toString(now)));
        }
        revision.bump();
        String impactDetail = operationalChanged ? " affected_projects=" + affected : "";
        audit.record(actor, OwnerAction.CODE_SET, subject,
                "changed state=" + state.name() + attributeDetail(wanted.attributes().changedFrom(current.attributes()))
                        + impactDetail);
        return new CodeResult(wanted, row.version() + 1, revision.current());
    }

    private static boolean operationalAttributeChanged(CommonCode current, CommonCode wanted) {
        for (CodeAttributeSlot slot : current.group().attributeSlots()) {
            if (!Objects.equals(current.attributes().get(slot.slot()), wanted.attributes().get(slot.slot()))) {
                return true;
            }
        }
        return false;
    }

    private long affectedProjects(CodeGroup group, CodeValue code) {
        return projectAttrs.countProjectsUsingCode(group, code);
    }

    /**
     * The attributes of the command over {@code current}: a slot the command leaves out or gives as {@code null} keeps its value.
     */
    private static CodeAttributes attributesOf(CodeCommand command, CodeAttributes current) {
        if (command.attributes() == null) {
            return current;
        }
        CodeAttributes next = current;
        for (int i = 0; i < command.attributes().size(); i++) {
            String value = command.attributes().get(i);
            if (value != null) {
                next = next.with(i + 1, value);
            }
        }
        return next;
    }

    /**
     * The attributes that a change stores: when the command changes any, the slots that the group declares are checked; a code
     * whose attributes stay is never checked again (a slot declared later never breaks a change of the names).
     */
    private static CodeAttributes checkedAttributes(CodeCommand command, CommonCode current) {
        CodeAttributes next = attributesOf(command, current.attributes());
        return Objects.equals(next, current.attributes()) ? next : next.checkedFor(current.group());
    }

    /** The slots that changed, for the audit row: empty when none did. */
    private static String attributeDetail(List<String> changed) {
        return changed.isEmpty() ? "" : " attributes=" + String.join(",", changed);
    }

    /** A code is never deleted: one that was there a moment ago and is gone is a broken database, not a business case. */
    private static InfrastructureException vanished(CodeGroup group, CodeValue code) {
        return new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                List.of("common code vanished: " + group.name() + "/" + code.value()));
    }

    /** The direction the command names, or {@code current} when it names none (CANONICAL for a code that is new). */
    private static CodeDirection directionOf(CodeCommand command, CodeDirection current) {
        if (VisibleText.isBlank("direction", command.direction())) {
            return current;
        }
        return Tokens.parse("direction", command.direction(), CodeDirection.values());
    }

    /**
     * The stored relations of a code keep their two ends under its direction (a directed kind in the order of the caller, any
     * other in canonical order), so the direction of a code that has relations cannot change: a relation stored under the
     * other direction would be read, and unlinked, the wrong way round. A relation that is being written at the same moment is
     * not counted yet, but it holds the entry of its kind (the version is raised, {@code LinkOperation}): the conditional update
     * of {@link #change} waits for it and, when it committed, finds another version and ends with VERSION_CONFLICT, so the
     * owner decides again and then finds the relation.
     */
    private void requireDirectionNotInUse(CommonCode existing, CommonCode wanted) {
        if (existing.direction() == wanted.direction() || existing.group() != CodeGroup.RELATION_KIND) {
            return;
        }
        long stored = links.countRelations(existing.code());
        if (stored > 0) {
            throw ValidationException.invalid("direction", ValidationReason.DIRECTION_IN_USE, String.valueOf(stored));
        }
    }

    @Transactional(readOnly = true)
    public List<CommonCode> list(CodeGroup group) {
        return codes.catalog(group).entries();
    }

    /**
     * The codes of one group, or of every group when {@code group} is null, retired ones included: the groups in the order of
     * {@link CodeGroup}, the codes of a group in their order of display.
     *
     * @throws ValidationException VALIDATION_FAILED on {@code group} when there is no such group
     */
    @Transactional(readOnly = true)
    public List<ListedCode> listed(@Nullable String group) {
        List<CodeGroup> groups = group == null ? List.of(CodeGroup.values())
                : List.of(Tokens.parse("group", group, CodeGroup.values()));
        return codes.versioned(groups).stream().sorted(Comparator.comparing(row -> row.code().group()))
                .map(row -> new ListedCode(row.code(), row.version())).toList();
    }

    /** The code revision: it moves whenever a code is changed, so a reader of the codes can tell when to read them again. */
    @Transactional(readOnly = true)
    public long revision() {
        return revision.current();
    }
}
