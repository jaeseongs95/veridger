// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.Confirmations;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.Shown;
import org.veridger.application.attachment.AttachmentLocations;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LinkedSetOrder;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.CodeValue;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.StoredRows;

/** A save of the owner that was decided on values which another request has changed since the page showed them. */
@VeridgerKind("INT")
@AttachmentContext
@ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class ChangedSinceReadTest {

    private static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, Duration.ofDays(30));

    /** One form of the owner on values of its own: what they are now, the fingerprint the page shows for them, and its save. */
    private record Form(Function<Scenario, Object> stored, Function<Scenario, String> shown, Save save) {
    }

    /** Saves one of three different values of the form, decided on the values with the fingerprint {@code shown}. */
    private interface Save {

        void with(Scenario s, int value, @Nullable String shown);
    }

    /** Makes the rows that the form changes. */
    private record EntryPoint(String name, Function<Scenario, Form> open) {

        @Override
        public String toString() {
            return name;
        }
    }

    /** The values that exist once for the whole server go back to what they are after an installation. */
    @AfterEach
    void restoreTheSettingsOfTheServer(LedgerAppContext ctx) {
        ctx.txVoid(() -> ctx.bean(DefaultProjectRepository.class).setDefaultProjectId(null));
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", sessions.currentPolicy().shown(),
                TestOwners.OWNER);
        AttachmentLocations places = ctx.bean(AttachmentLocations.class);
        places.select(places.availablePaths().getFirst().toString(), places.shown(), TestOwners.OWNER);
        AttachmentUploadPolicy uploads = ctx.bean(AttachmentUploadPolicy.class);
        uploads.setManifestLimitKiB(256, uploads.shown(), TestOwners.OWNER);
        OAuthSettingService settings = ctx.bean(OAuthSettingService.class);
        settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                OAuthSettingService.shown(settings.readStored()), CEILING, TestOwners.OWNER, () -> { });
        OAuthTokenPolicyService tokens = ctx.bean(OAuthTokenPolicyService.class);
        tokens.resetPolicy(tokens.currentStoredPolicy().shown(), TestOwners.OWNER);
    }

    static Stream<EntryPoint> entryPoints() {
        return Stream.of(
                new EntryPoint("name of a session", ChangedSinceReadTest::alias),
                new EntryPoint("name given with the first grant", ChangedSinceReadTest::aliasOfAGrant),
                new EntryPoint("default project", ChangedSinceReadTest::defaultProject),
                new EntryPoint("lifetime of the console sessions", ChangedSinceReadTest::sessionPolicy),
                new EntryPoint("attachment place by its name", ChangedSinceReadTest::attachmentPlace),
                new EntryPoint("attachment place from the list", ChangedSinceReadTest::listedAttachmentPlace),
                new EntryPoint("upload limit", ChangedSinceReadTest::uploadLimit),
                new EntryPoint("OAuth settings", ChangedSinceReadTest::oauthSetting),
                new EntryPoint("token lifetimes", ChangedSinceReadTest::tokenPolicy),
                new EntryPoint("OAuth client", ChangedSinceReadTest::oauthClient),
                new EntryPoint("name of a shared rule set", ChangedSinceReadTest::ruleSetName),
                new EntryPoint("order of the linked rule sets", ChangedSinceReadTest::ruleSetOrder));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10127")
    @ParameterizedTest(name = "{0}")
    @MethodSource("entryPoints")
    @DisplayName("A save decided on values that another save has changed since is refused with CHANGED_SINCE_READ, one that does not say what it was decided on is refused as incomplete, both leave the stored values and the audit trail as they were, and a save decided on the values of now is stored and audited")
    void aSaveNeedsTheValuesOfNow(EntryPoint entryPoint, Scenario s) {
        Form form = entryPoint.open().apply(s);
        String read = form.shown().apply(s);
        form.save().with(s, 1, read);
        Object stored = form.stored().apply(s);
        long audited = auditRows(s);

        Expect.fails(() -> form.save().with(s, 2, read), ConflictCode.CHANGED_SINCE_READ);
        Expect.refused(() -> form.save().with(s, 2, null), "shown", ValidationReason.REQUIRED);

        assertThat(form.stored().apply(s)).as("the change that came first").isEqualTo(stored);
        assertThat(auditRows(s)).as("the refused saves leave no audit row").isEqualTo(audited);

        form.save().with(s, 2, form.shown().apply(s));
        assertThat(form.stored().apply(s)).isNotEqualTo(stored);
        assertThat(auditRows(s)).isGreaterThan(audited);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10128")
    @Test
    @DisplayName("A reset of the token lifetimes that was decided on other lifetimes than those stored now is refused with CHANGED_SINCE_READ, and one without them as incomplete; the stored lifetimes stay and no audit row is written")
    void aResetNeedsTheLifetimesOfNow(Scenario s) {
        OAuthTokenPolicyService policy = s.bean(OAuthTokenPolicyService.class);
        String read = policy.currentStoredPolicy().shown();
        policy.updatePolicy("3h", "9d", read, TestOwners.OWNER);
        long audited = auditRows(s);

        Expect.fails(() -> policy.resetPolicy(read, TestOwners.OWNER), ConflictCode.CHANGED_SINCE_READ);
        Expect.refused(() -> policy.resetPolicy(" ", TestOwners.OWNER), "shown", ValidationReason.REQUIRED);

        assertThat(policy.currentStoredPolicy().accessTokenTtl()).isEqualTo(Duration.ofHours(3));
        assertThat(auditRows(s)).isEqualTo(audited);
        policy.resetPolicy(policy.currentStoredPolicy().shown(), TestOwners.OWNER);
        assertThat(policy.currentStoredPolicy().overridden()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10129")
    @Test
    @DisplayName("Of two changes of the default project that were decided on the same default and wait for its row at the same time, the first one is stored and the second one is refused with CHANGED_SINCE_READ, although each names another project")
    void ofTwoChangesAtOnceTheSecondIsRefused(Scenario s) throws Exception {
        ProjectService projects = s.bean(ProjectService.class);
        String first = s.projectId();
        String second = s.otherProject();
        String read = shownDefault(s);
        long firstVersion = projectVersion(s, first);
        long secondVersion = projectVersion(s, second);
        HeldTransaction<Integer> row = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM default_project WHERE id = 1 FOR UPDATE").query(Integer.class).single());
        HeldTransaction.Met<Optional<ErrorCode>, Optional<ErrorCode>> met = row.commitBeforeBoth(
                () -> Expect.outcome(() -> projects.setDefault(new DefaultCommand(first, true, firstVersion, read),
                        TestOwners.OWNER)),
                () -> Expect.outcome(() -> projects.setDefault(new DefaultCommand(second, true, secondVersion, read),
                        TestOwners.OWNER)));

        assertThat(met.first()).isEmpty();
        assertThat(met.second()).contains(ConflictCode.CHANGED_SINCE_READ);
        assertThat(storedDefault(s)).isEqualTo(first);
        assertThat(projectVersion(s, second)).as("the refused project keeps its version").isEqualTo(secondVersion);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10130")
    @Test
    @DisplayName("The form that adds grants to a session is refused with PROJECT_HAS_GRANTS when the session holds a live grant on the project: the grants keep their expiry and their note, and neither a grant nor an audit row nor a name is written; a project without a live grant gets its first ones")
    void aFirstGrantReplacesNone(Scenario s) {
        SessionAliasService aliases = s.bean(SessionAliasService.class);
        String author = "first" + s.code().toLowerCase(Locale.ROOT) + ":one";
        String none = Shown.of((Object) null);
        aliases.grant(new GrantCommand(author, s.projectId(), List.of("issue_create"), "2099-01-01T00:00:00Z", "kept"), "First name",
                none, TestOwners.OWNER);
        List<Map<String, @Nullable Object>> grants = grants(s, author);
        long audited = auditRows(s);

        Expect.refused(() -> aliases.grant(new GrantCommand(author, s.projectId(), List.of("issue_create", "task_create"), null,
                "replaced"), "Second name", Shown.of("First name"), TestOwners.OWNER), "project",
                ValidationReason.PROJECT_HAS_GRANTS);

        assertThat(grants(s, author)).hasSize(1).isEqualTo(grants);
        assertThat(aliasOf(s, author)).isEqualTo("First name");
        assertThat(auditRows(s)).isEqualTo(audited);
        aliases.grant(new GrantCommand(author, s.otherProject(), List.of("issue_create"), null, null), null, null, TestOwners.OWNER);
        assertThat(grants(s, author)).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10131")
    @Test
    @DisplayName("A form that changes a common code is refused with VERSION_CONFLICT when the code has another version than the page showed, also when it only retires the code; a form that adds a code is refused with DUPLICATE_KEY when the code exists; a change of a code that does not exist is NOT_FOUND; none of them changes the code or writes an audit row; the version of now is stored")
    void aCodeIsChangedFromTheVersionTheFormShowed(Scenario s) {
        CommonCodeService codes = s.bean(CommonCodeService.class);
        String name = "SEEN_" + s.code();
        Confirmations confirmed = new Confirmations(true, true);
        codes.set(code(name, "First", "ACTIVE"), null, confirmed, TestOwners.OWNER);
        long read = codeVersion(s, name);
        codes.set(code(name, "Second", "ACTIVE"), read, confirmed, TestOwners.OWNER);
        long audited = auditRows(s);

        Expect.fails(() -> codes.set(code(name, "Third", "ACTIVE"), read, confirmed, TestOwners.OWNER),
                ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> codes.set(code(name, "First", "INACTIVE"), read, confirmed, TestOwners.OWNER),
                ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> codes.set(code(name, "Second", "ACTIVE"), read, confirmed, TestOwners.OWNER),
                ConflictCode.VERSION_CONFLICT);
        Expect.fails(() -> codes.set(code(name, "Third", "ACTIVE"), null, confirmed, TestOwners.OWNER),
                ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> codes.set(code(name + "_X", "Third", "ACTIVE"), read, confirmed, TestOwners.OWNER),
                LookupCode.NOT_FOUND);

        assertThat(codeVersion(s, name)).isEqualTo(read + 1);
        assertThat(s.bean(CommonCodeRepository.class).find(CodeGroup.ISSUE_CATEGORY, CodeValue.of(name)).orElseThrow().nameEn())
                .isEqualTo("Second");
        assertThat(auditRows(s)).isEqualTo(audited);
        codes.set(code(name, "Third", "INACTIVE"), read + 1, confirmed, TestOwners.OWNER);
        assertThat(codeVersion(s, name)).isEqualTo(read + 2);
    }

    // ---- the forms ----

    private static Form alias(Scenario s) {
        String author = s.actorWith("issue_create");
        SessionAliasService aliases = s.bean(SessionAliasService.class);
        return new Form(x -> String.valueOf(aliasOf(x, author)), x -> Shown.of(aliasOf(x, author)),
                (_, value, shown) -> aliases.rename(author, "Name " + value, shown, TestOwners.OWNER));
    }

    /** The first save names the session by a rename; the grants that follow bring a name of their own. */
    private static Form aliasOfAGrant(Scenario s) {
        String author = s.actorWith("issue_create");
        String other = s.otherProject();
        SessionAliasService aliases = s.bean(SessionAliasService.class);
        return new Form(x -> List.of(String.valueOf(aliasOf(x, author)), grants(x, author)), x -> Shown.of(aliasOf(x, author)),
                (_, value, shown) -> {
                    if (value == 1) {
                        aliases.rename(author, "Name 1", shown, TestOwners.OWNER);
                    } else {
                        aliases.grant(new GrantCommand(author, other, List.of("issue_create"), null, null), "Name " + value,
                                shown, TestOwners.OWNER);
                    }
                });
    }

    private static Form defaultProject(Scenario s) {
        List<String> ids = List.of(s.projectId(), s.otherProject());
        return new Form(x -> String.valueOf(storedDefault(x)), ChangedSinceReadTest::shownDefault,
                (x, value, shown) -> x.bean(ProjectService.class).setDefault(new DefaultCommand(ids.get(value - 1), true,
                        projectVersion(x, ids.get(value - 1)), shown), TestOwners.OWNER));
    }

    private static Form sessionPolicy(Scenario s) {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        return new Form(_ -> sessions.currentPolicy(), _ -> sessions.currentPolicy().shown(),
                (_, value, shown) -> sessions.updatePolicy(100 + value, "minutes", shown, TestOwners.OWNER));
    }

    private static Form attachmentPlace(Scenario s) {
        AttachmentLocations places = attachmentPlaces(s);
        String name = "seen-" + s.code().toLowerCase(Locale.ROOT) + "-";
        return new Form(_ -> places.activePath(), _ -> places.shown(),
                (_, value, shown) -> assertThat(places.create(name + value, shown, TestOwners.OWNER))
                        .isEqualTo(AttachmentLocations.Change.SAVED));
    }

    /** The first save makes a place, the later one goes back to the attachment directory, which is in the list. */
    private static Form listedAttachmentPlace(Scenario s) {
        AttachmentLocations places = attachmentPlaces(s);
        String directory = places.availablePaths().getFirst().toString();
        String name = "listed-" + s.code().toLowerCase(Locale.ROOT);
        return new Form(_ -> places.activePath(), _ -> places.shown(), (_, value, shown) -> assertThat(value == 1
                ? places.create(name, shown, TestOwners.OWNER)
                : places.select(directory, shown, TestOwners.OWNER)).isEqualTo(AttachmentLocations.Change.SAVED));
    }

    /** The places of a server that has stored an attachment: its attachment directory exists. */
    private static AttachmentLocations attachmentPlaces(Scenario s) {
        s.bean(PrivateFiles.class).ensureDirectory(s.bean(AttachmentProperties.class).directory());
        return s.bean(AttachmentLocations.class);
    }

    private static Form uploadLimit(Scenario s) {
        AttachmentUploadPolicy policy = s.bean(AttachmentUploadPolicy.class);
        return new Form(_ -> policy.manifestLimitKiB(), _ -> policy.shown(),
                (_, value, shown) -> assertThat(policy.setManifestLimitKiB(2000 + value, shown, TestOwners.OWNER)).isTrue());
    }

    private static Form oauthSetting(Scenario s) {
        OAuthSettingService settings = s.bean(OAuthSettingService.class);
        return new Form(_ -> settings.readStored(), _ -> OAuthSettingService.shown(settings.readStored()),
                (_, value, shown) -> settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, true, 20 + value, "7d",
                        List.of()), shown, CEILING, TestOwners.OWNER, () -> { }));
    }

    private static Form tokenPolicy(Scenario s) {
        OAuthTokenPolicyService policy = s.bean(OAuthTokenPolicyService.class);
        return new Form(_ -> policy.currentStoredPolicy(), _ -> policy.currentStoredPolicy().shown(),
                (_, value, shown) -> policy.updatePolicy(value + "h", "12d", shown, TestOwners.OWNER));
    }

    private static Form oauthClient(Scenario s) {
        OAuthAdminService admin = s.bean(OAuthAdminService.class);
        List<String> redirects = List.of("https://studio.example.test/cb");
        String id = admin.registerManualClient(new ManualClientCommand("Studio", redirects, OAuthClientAuthMethod.NONE),
                TestOwners.OWNER).client().clientId();
        return new Form(_ -> admin.findClient(id).orElseThrow(), _ -> OAuthAdminService.shown(admin.findClient(id).orElseThrow()),
                (_, value, shown) -> admin.updateManualClient(new UpdateManualClientCommand(id, "Studio " + value, redirects), shown,
                        TestOwners.OWNER));
    }

    private static Form ruleSetName(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        String code = "SEEN" + s.code();
        sets.addSharedSet(code, "Seen", TestOwners.OWNER);
        return new Form(_ -> read.findSet(code).name(), _ -> Shown.of(read.findSet(code).name()),
                (_, value, shown) -> sets.renameSharedSet(code, "Seen " + value, shown, TestOwners.OWNER));
    }

    private static Form ruleSetOrder(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleReadService read = s.bean(WorkRuleReadService.class);
        String a = "ORDA" + s.code();
        String b = "ORDB" + s.code();
        sets.addSharedSet(a, "A", TestOwners.OWNER);
        sets.addSharedSet(b, "B", TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), a, 10, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), b, 20, TestOwners.OWNER);
        return new Form(x -> read.linkedSetsOfProject(x.projectId()), x -> LinkedSetOrder.shown(read, x.projectId()),
                (x, value, shown) -> sets.reorderLinkedSets(x.projectId(), value == 1 ? List.of(b, a) : List.of(a, b), shown,
                        TestOwners.OWNER));
    }

    // ---- what is stored ----

    private static CodeCommand code(String name, String nameEn, String state) {
        return CodeCommand.of("ISSUE_CATEGORY", name, "이름", nameEn, null, null, 70, state);
    }

    private static long codeVersion(Scenario s, String name) {
        return s.bean(CommonCodeRepository.class).findVersioned(CodeGroup.ISSUE_CATEGORY, CodeValue.of(name)).orElseThrow()
                .version();
    }

    private static long auditRows(Scenario s) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single();
    }

    private static @Nullable String storedDefault(Scenario s) {
        return s.ctx().jdbc().sql("SELECT project_id FROM default_project WHERE id = 1").query(String.class).optional()
                .orElse(null);
    }

    private static String shownDefault(Scenario s) {
        return Shown.of(storedDefault(s));
    }

    private static long projectVersion(Scenario s, String id) {
        return s.ctx().jdbc().sql("SELECT version FROM project WHERE id = :id").param("id", id).query(Long.class).single();
    }

    private static @Nullable String aliasOf(Scenario s, String author) {
        return s.bean(SessionAliasService.class).sessionsFor(List.of(author)).getLast().alias();
    }

    private static List<Map<String, @Nullable Object>> grants(Scenario s, String author) {
        return s.ctx().jdbc().sql("SELECT id, project_id, grant_scope, expires_at, note, revoked_at FROM session_grant "
                + "WHERE author_id = :author ORDER BY id").param("author", author).query().listOfRows();
    }
}
