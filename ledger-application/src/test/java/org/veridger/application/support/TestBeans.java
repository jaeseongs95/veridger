// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.admin.CaseResultPages;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.MilestoneCasesTab;
import org.veridger.application.admin.MilestoneCloseGuard;
import org.veridger.application.admin.MilestoneOrderBackfill;
import org.veridger.application.admin.MilestoneOrderNumbering;
import org.veridger.application.admin.MilestoneReleaseChecks;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.TestCaseScreens;
import org.veridger.application.admin.TestCaseViews;
import org.veridger.application.admin.TestRunScreens;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestsCardItems;
import org.veridger.application.admin.TestsCards;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.AttachmentReaders;
import org.veridger.application.attachment.AttachmentRekey;
import org.veridger.application.attachment.KeptAttachments;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiOidcExchangeSteps;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.ExchangeRateLimitConfiguration;
import org.veridger.application.ci.OidcJwtVerifier;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.ci.http.HttpOidcKeySource;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.AuthorizeRequests;
import org.veridger.application.oauth.CiCredentialsTab;
import org.veridger.application.oauth.ConsentGrants;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.SigningKeysTab;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.CaseRows;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.HistoryRedaction;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.IssueObservations;
import org.veridger.application.read.LinkReads;
import org.veridger.application.read.LinkedRecords;
import org.veridger.application.read.ListService;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.TestCaseReads;
import org.veridger.application.read.TestCheckReads;
import org.veridger.application.read.TestReadService;
import org.veridger.application.read.TestRunReads;
import org.veridger.application.read.TestStandingReads;
import org.veridger.application.tests.RecordTexts;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.write.BatchLockPlanner;
import org.veridger.application.write.BatchMilestonePins;
import org.veridger.application.write.CaseMilestones;
import org.veridger.application.write.ConsoleTestCaseOperation;
import org.veridger.application.write.CorrectOperation;
import org.veridger.application.write.LinkOperation;
import org.veridger.application.write.LinkSubjects;
import org.veridger.application.write.NewItemIds;
import org.veridger.application.write.NewLinks;
import org.veridger.application.write.RecordCaseOperation;
import org.veridger.application.write.RecordVerificationOperation;
import org.veridger.application.write.SaveOperation;
import org.veridger.application.write.ScopeLinkChange;
import org.veridger.application.write.TestCaseSaveOperation;
import org.veridger.application.write.TestIngestRoom;
import org.veridger.application.write.TestIngestSteps;
import org.veridger.application.write.TestLinkOperation;
import org.veridger.application.write.TestMilestones;
import org.veridger.application.write.TestResultRows;
import org.veridger.application.write.TestResultsOperation;
import org.veridger.application.write.TestRuns;
import org.veridger.application.write.TestSyncOperation;
import org.veridger.application.write.TestTags;
import org.veridger.application.write.TransitionOperation;
import org.veridger.application.write.WriteTools;

/**
 * A container of its own for one use in a test. The test gives what stands in (mocks, fakes, values) for one part of the
 * product; Spring connects it with its other parts. Every call makes new parts, so no test sees what another one did.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestBeans {

    /** The parts of the attachment files, for a test that makes their store itself. */
    public static final List<Class<?>> ATTACHMENT_FILES = List.of(PrivateFiles.class, AttachmentKeys.class, SegmentCipher.class,
            StorageKeys.class);

    /**
     * The parts of the product that a class is connected with, listed here once; the parts of a part follow from its own entry.
     */
    private static final Map<Class<?>, List<Class<?>>> PARTS = Map.ofEntries(
            Map.entry(AdrReadService.class, List.of(Cursors.class)),
            Map.entry(AttachmentKeys.class, List.of(PrivateFiles.class)),
            Map.entry(AttachmentRekey.class, List.of(StorageKeys.class)),
            Map.entry(AttentionService.class, List.of(Cursors.class)),
            Map.entry(AuthorizeRequests.class, List.of(LedgerJson.class)),
            Map.entry(BatchLockPlanner.class, List.of(BatchMilestonePins.class)),
            Map.entry(CaseResultPages.class, List.of(Cursors.class)),
            Map.entry(CatalogService.class, List.of(Cursors.class)),
            Map.entry(CiOidcExchangeService.class, List.of(CiOidcExchangeSteps.class, ExchangeRateLimitConfiguration.class)),
            Map.entry(CiTokenService.class, List.of(OwnerAuditWriter.class)),
            Map.entry(ConsoleTestCaseOperation.class, List.of(CaseMilestones.class)),
            Map.entry(CorrectOperation.class, List.of(WriteTools.class)),
            Map.entry(DetailScreens.class, List.of(TestsCards.class)),
            Map.entry(DetailService.class, List.of(LinkedRecords.class, IssueObservations.class)),
            Map.entry(HistoryRedaction.class, List.of(LedgerJson.class)),
            Map.entry(HistoryService.class, List.of(Cursors.class)),
            Map.entry(HttpOidcKeySource.class, List.of(LedgerJson.class)),
            Map.entry(LinkOperation.class, List.of(WriteTools.class)),
            Map.entry(ListService.class, List.of(Cursors.class)),
            Map.entry(MilestoneOrderBackfill.class, List.of(MilestoneOrderNumbering.class)),
            Map.entry(MilestoneOrderNumbering.class, List.of(LedgerJson.class)),
            Map.entry(MilestoneScreens.class, List.of(MilestoneService.class)),
            Map.entry(MilestoneService.class, List.of(MilestoneCloseGuard.class)),
            Map.entry(MilestoneWorkspaceScreens.class, List.of(MilestoneCasesTab.class, Cursors.class,
                MilestoneReleaseChecks.class)),
            Map.entry(NewLinks.class, List.of(TestTags.class)),
            Map.entry(OAuthAdminService.class, List.of(LedgerJson.class)),
            Map.entry(OAuthConsentService.class, List.of(AuthorizeRequests.class, ConsentGrants.class)),
            Map.entry(OAuthPruner.class, List.of(OAuthPruneService.class)),
            Map.entry(OAuthScreens.class, List.of(SigningKeysTab.class, CiCredentialsTab.class)),
            Map.entry(OAuthSettingService.class, List.of(LedgerJson.class)),
            Map.entry(OAuthTokenPolicyService.class, List.of(OwnerAuditWriter.class)),
            Map.entry(OidcJwtVerifier.class, List.of(LedgerJson.class)),
            Map.entry(OidcTrustService.class, List.of(LedgerJson.class, OwnerAuditWriter.class)),
            Map.entry(ProjectAttributeService.class, List.of(WorkRuleEnforcementPolicy.class)),
            Map.entry(RecordCaseOperation.class, List.of(WriteTools.class)),
            Map.entry(RecordVerificationOperation.class, List.of(WriteTools.class)),
            Map.entry(SaveOperation.class, List.of(WriteTools.class, NewItemIds.class)),
            Map.entry(ScopeLinkChange.class, List.of(CaseMilestones.class)),
            Map.entry(SearchService.class, List.of(Cursors.class)),
            Map.entry(SigningKeysTab.class, List.of(LedgerJson.class)),
            Map.entry(TestCaseReads.class, List.of(CaseRows.class)),
            Map.entry(TestCaseSaveOperation.class, List.of(WriteTools.class, TestMilestones.class, TestTags.class,
                CaseMilestones.class)),
            Map.entry(TestCaseScreens.class, List.of(CaseRows.class, TestCaseViews.class, CaseResultPages.class)),
            Map.entry(TestIngestSteps.class, List.of(TestResultRows.class)),
            Map.entry(TestLinkOperation.class, List.of(WriteTools.class, NewLinks.class, LinkSubjects.class,
                ScopeLinkChange.class, TestMilestones.class)),
            Map.entry(TestReadService.class, List.of(Cursors.class, TestCaseReads.class, TestRunReads.class,
                TestStandingReads.class, TestCheckReads.class)),
            Map.entry(TestResultsOperation.class, List.of(WriteTools.class, CaseMilestones.class, TestRuns.class,
                TestIngestRoom.class, TestResultRows.class)),
            Map.entry(TestRunScreens.class, List.of(Cursors.class)),
            Map.entry(TestScreens.class, List.of(Cursors.class, TestCaseViews.class)),
            Map.entry(TestStandingReads.class, List.of(LinkReads.class, CaseRows.class)),
            Map.entry(TestSyncOperation.class, List.of(WriteTools.class, CaseMilestones.class, TestIngestRoom.class)),
            Map.entry(TestsCardItems.class, List.of(RecordTexts.class)),
            Map.entry(TestsCards.class, List.of(TestsCardItems.class)),
            Map.entry(TransitionOperation.class, List.of(WriteTools.class)),
            Map.entry(UploadService.class, List.of(LedgerJson.class, StorageKeys.class, KeptAttachments.class,
                AttachmentReaders.class)));

    /** The container of these parts of the product, with these objects standing in for everything else that they ask for. */
    public static AnnotationConfigApplicationContext context(List<?> given, List<Class<?>> parts) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        // the components of the attachments exist only where the attachments are configured
        TestPropertyValues.of("ledger.attachments.directory=configured").applyTo(context);
        List<ObjectProvider<?>> providers = new ArrayList<>();
        for (int index = 0; index < given.size(); index++) {
            Object each = given.get(index);
            if (each instanceof ObjectProvider<?> provider) {
                providers.add(provider);
                continue;
            }
            // the random source is asked for by name
            String name = each instanceof SecureRandom ? LedgerIdConfiguration.RANDOM : "given" + index;
            context.getBeanFactory().registerSingleton(name, each);
        }
        context.register(parts.toArray(Class<?>[]::new));
        // Spring makes a provider of its own, so one that a test gives goes to the constructor that asks for a provider
        for (ObjectProvider<?> provider : providers) {
            for (String name : context.getBeanDefinitionNames()) {
                if (context.getBeanDefinition(name) instanceof AbstractBeanDefinition definition && definition.hasBeanClass()
                        && parts.contains(definition.getBeanClass())) {
                    definition.getConstructorArgumentValues().addGenericArgumentValue(provider, ObjectProvider.class.getName());
                }
            }
        }
        context.refresh();
        return context;
    }

    /**
     * The one part that the test asks for, connected to its other parts. The container is closed before the part is handed out: no
     * part of the product holds anything that a close would end.
     */
    public static <T> T assemble(Class<T> subject, List<?> given) {
        Set<Class<?>> parts = new LinkedHashSet<>();
        addWithParts(subject, given, parts);
        try (AnnotationConfigApplicationContext context = context(given, List.copyOf(parts))) {
            return context.getBean(subject);
        }
    }

    /** The part and what it is connected with, but nothing of a part that the test stands in for. */
    private static void addWithParts(Class<?> part, List<?> given, Set<Class<?>> parts) {
        if (parts.add(part)) {
            PARTS.getOrDefault(part, List.of()).stream().filter(next -> given.stream().noneMatch(next::isInstance))
                    .forEach(next -> addWithParts(next, given, parts));
        }
    }
}
