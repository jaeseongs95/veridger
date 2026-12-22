// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.TestTagResult;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/**
 * Keeps the tags that the test cases of a project can carry: a tag is made with its code and its name, renamed, retired and
 * brought back. It is never deleted, so the cases and the scope selectors that have it keep it, whatever its state; a retired one
 * is given to no other ({@link TestTags}). Two tags of a project never have the same name.
 *
 * <p>Locks, in this order: the row of the project and the grant {@code test_sync} of the project. One history row of entity
 * {@code test_tag} records the change.
 */
@Component
public class TestTagOperation extends WriteOperation<TestTagCommand, TestTagResult> {

    private static final String ENTITY = HistoryEntity.TEST_TAG.token();

    private final WriteGate gate;
    private final Rows rows;
    private final TestMilestones milestones;
    private final TestTagRepository tags;
    private final HistoryWriter history;
    private final Clock clock;

    TestTagOperation(WriteGate gate, ReceiptService receipts, Rows rows, TestMilestones milestones, TestTagRepository tags,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.BATCH, TestTagResult.class);
        this.gate = gate;
        this.rows = rows;
        this.milestones = milestones;
        this.tags = tags;
        this.history = history;
        this.clock = clock;
    }

    /** What the operation does to a tag. */
    enum Action implements Token {
        CREATE, RENAME, RETIRE, RESTORE;

        @Override
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The request as read: a name to make or rename a tag, the version of an existing one. */
    private record Request(Action action, String code, @Nullable String name, @Nullable Long expectedVersion) {
    }

    @Override
    protected Lookup resolve(TestTagCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(), Scope.TEST_SYNC)));
    }

    @Override
    protected Prepared<TestTagResult> prepare(TestTagCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        Request r = request(c);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("action", r.action().token()).text("code", r.code()).text("name", r.name())
                .text("expected_version", r.expectedVersion() == null ? null : r.expectedVersion().toString())
                .text("reason", c.reason());
        return new Prepared<>(payload, ctx -> {
            ctx.pinProject(rows, project);
            if (!ctx.session().console()) {
                ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
            }
            milestones.requireEnabled(project.value());
            return r.action() == Action.CREATE ? create(ctx, project.value(), r) : change(ctx, project.value(), r);
        });
    }

    private TestTagResult create(WriteContext ctx, String project, Request r) {
        String name = Objects.requireNonNull(r.name());
        if (tags.find(project, r.code()).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(ENTITY + " " + r.code()));
        }
        requireFreeName(project, name);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TestTagRepository.Tag made = new TestTagRepository.Tag(project, r.code(), name, TestTagState.ACTIVE, 0L,
                ctx.author().value(), now);
        tags.insert(made);
        return recorded(ctx, made, HistoryOp.CREATE, ChangeSet.empty().with("name", null, name));
    }

    private TestTagResult change(WriteContext ctx, String project, Request r) {
        long expected = Objects.requireNonNull(r.expectedVersion());
        TestTagRepository.Tag tag = tags.find(project, r.code()).orElseThrow(() -> Rows.notFound(ENTITY, r.code()));
        if (tag.version() != expected) {
            throw Rows.versionConflict(ENTITY, r.code(), expected, tag.version());
        }
        String name = r.name() == null ? tag.name() : r.name();
        TestTagState state = switch (r.action()) {
            case RETIRE -> TestTagState.RETIRED;
            case RESTORE -> TestTagState.ACTIVE;
            case CREATE, RENAME -> tag.state();
        };
        ChangeSet changes = ChangeSet.empty().withIfChanged("name", tag.name(), name)
                .withIfChanged("state", tag.state().token(), state.token());
        if (changes.isEmpty()) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }
        if (!Objects.equals(tag.name(), name)) {
            requireFreeName(project, name);
        }
        TestTagRepository.Tag changed = new TestTagRepository.Tag(project, tag.code(), name, state, tag.version() + 1,
                tag.createdBy(), tag.createdAt());
        if (!tags.update(changed, expected)) {
            long current = tags.find(project, r.code()).map(TestTagRepository.Tag::version).orElse(-1L);
            throw Rows.versionConflict(ENTITY, r.code(), expected, current);
        }
        return recorded(ctx, changed, HistoryOp.EDIT, changes);
    }

    private void requireFreeName(String project, String name) {
        tags.findByName(project, name).ifPresent(other -> {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(ENTITY + " " + other.code() + " " + name));
        });
    }

    private TestTagResult recorded(WriteContext ctx, TestTagRepository.Tag tag, HistoryOp op, ChangeSet changes) {
        String id = HistoryKey.tagEntityId(tag.projectId(), tag.code());
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_TAG, id, op, changes)
                .withOwner(id).withProject(tag.projectId()));
        return new TestTagResult(WriteStatus.COMMITTED, tag.projectId(), tag.code(), tag.name(), tag.state().token(),
                tag.version(), historyId, ctx.author().value(), ctx.login());
    }

    private static Request request(TestTagCommand c) {
        Action action = Tokens.parse("action", c.action() == null ? null : c.action().strip().toLowerCase(Locale.ROOT),
                Action.values());
        String code = TestCaseText.requiredTagCode(c.code(), "code");
        boolean names = action == Action.CREATE || action == Action.RENAME;
        if (!names && c.name() != null) {
            throw ValidationException.invalid("name", ValidationReason.EXISTS_ONLY_FOR,
                    Action.CREATE.token() + ", " + Action.RENAME.token());
        }
        String name = names ? TestCaseText.requiredTagName(c.name(), "name") : null;
        if (action == Action.CREATE && c.expectedVersion() != null) {
            throw ValidationException.invalid("expected_version", ValidationReason.EXISTS_ONLY_FOR,
                    String.join(", ", Action.RENAME.token(), Action.RETIRE.token(), Action.RESTORE.token()));
        }
        if (action != Action.CREATE && c.expectedVersion() == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        return new Request(action, code, name, c.expectedVersion());
    }
}
