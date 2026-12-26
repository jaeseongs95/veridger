// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.workrule.WorkRuleModels.AckView;
import org.veridger.application.workrule.WorkRuleModels.CompositionEntry;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleModels.ExportComparison;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleModels.ProposalView;
import org.veridger.application.workrule.WorkRuleModels.RuleChangePair;
import org.veridger.application.workrule.WorkRuleModels.RuleChanges;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckRow;
import org.veridger.application.workrule.WorkRuleModels.RuleItemView;
import org.veridger.application.workrule.WorkRuleModels.RuleNotice;
import org.veridger.application.workrule.WorkRuleModels.RuleSetView;
import org.veridger.application.workrule.WorkRuleModels.RuleViolationView;
import org.veridger.application.workrule.WorkRuleModels.RulesExport;
import org.veridger.application.workrule.WorkRuleModels.RulesSnapshot;
import org.veridger.application.workrule.WorkRuleModels.SetRevView;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.AckRow;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.database.repository.WorkRuleReadRepository.LinkedSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.ProposalRow;
import org.veridger.database.repository.WorkRuleReadRepository.RevSetRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleRow;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRevRow;
import org.veridger.database.repository.WorkRuleReadRepository.SetRow;
import org.veridger.database.repository.WorkRuleReadRepository.WaiverRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleCanonical;
import org.veridger.domain.workrule.WorkRuleCheckStatus;
import org.veridger.domain.workrule.WorkRuleFormat;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRuleMarkdown;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;

/**
 * Pure read-only queries for project work rules (MCP {@code ledger_rules}, MCP resource/prompt, {@code rules_notice},
 * verification rule-check tables, CLI export, and admin web views). Reads published rules exclusively from immutable
 * revision and version tables.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class WorkRuleReadService {

    private final WorkRuleReadRepository read;
    private final WorkRuleEnforcementPolicy policy;
    private final ProjectRepository projects;
    private final LinkRepository links;
    private final VerificationRepository verifications;
    private final GrantStateRepository grants;
    private final Clock clock;

    /**
     * Reads the current published rulebook for {@code projectId} in JSON or deterministic Markdown format.
     * Drafts are never exposed. Overridden rules remain included in the list.
     */
    public RulesSnapshot readRules(String projectId, @Nullable String phase, @Nullable String role,
            @Nullable Boolean includeText, @Nullable Long sinceRev, @Nullable String format, @Nullable String lang,
            @Nullable List<String> fields) {
        ProjectId id = ProjectId.of(projectId);
        if (!projects.existsById(id)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value()));
        }
        WorkRuleFormat fmt = WorkRuleFormat.parseOrDefault("format", format);
        String language = WorkRuleMarkdown.parseLang(lang);
        boolean hasFilter = (phase != null && !phase.isBlank()) || (role != null && !role.isBlank())
                || sinceRev != null || (fields != null && !fields.isEmpty());
        if (fmt == WorkRuleFormat.MARKDOWN && hasFilter) {
            throw ValidationException.invalid("format", ValidationReason.WORK_RULES_MARKDOWN_CONFLICT);
        }

        HeadRow head = read.findHead(id.value())
                .orElse(new HeadRow(id.value(), 0L, null, 0L));
        RulesEnforce enforce = policy.currentForGate(id.value());
        List<RevSetRow> compRows = read.compositionOf(id.value(), head.revNo());
        List<CompositionEntry> composition = compRows.stream()
                .map(c -> new CompositionEntry(c.setCode(), c.setRevNo(), c.setSha256())).toList();
        List<RuleVerRow> allRules = read.rulesOfProjectRev(id.value(), head.revNo());

        if (fmt == WorkRuleFormat.MARKDOWN) {
            List<WorkRuleCanonical.SetEntry> setEntries = compRows.stream()
                    .map(c -> new WorkRuleCanonical.SetEntry(c.setCode(), c.setRevNo(), c.setSha256())).toList();
            WorkRuleMarkdown.Snapshot mdSnapshot = new WorkRuleMarkdown.Snapshot(id.value(), head.revNo(),
                    head.sha256(), setEntries, allRules.stream().map(WorkRuleReadService::toMarkdownRule).toList());
            String md = WorkRuleMarkdown.render(mdSnapshot, language);
            return new RulesSnapshot(id.value(), head.revNo(), head.sha256(), enforce, composition, List.of(), null,
                    md);
        }

        WorkRulePhase filterPhase = phase == null || phase.isBlank() ? null
                : Tokens.parse("phase", phase, WorkRulePhase.values());
        WorkRuleRole filterRole = role == null || role.isBlank() ? null
                : Tokens.parse("role", role, WorkRuleRole.values());
        boolean withText = Boolean.TRUE.equals(includeText) || filterPhase != null;

        List<RuleVerRow> filtered = filterRules(allRules, filterPhase, filterRole);
        List<RuleItemView> views = filtered.stream().map(r -> toRuleView(r, withText)).toList();

        RuleChanges changes = null;
        if (sinceRev != null) {
            if (sinceRev < 0 || sinceRev > head.revNo()) {
                throw ValidationException.invalid("since_rev", ValidationReason.OUT_OF_RANGE, "0",
                        Long.toString(head.revNo()));
            }
            List<RuleVerRow> prev = sinceRev == 0 ? List.of()
                    : filterRules(read.rulesOfProjectRev(id.value(), sinceRev), filterPhase, filterRole);
            changes = diffRules(prev, filtered, withText);
        }
        return new RulesSnapshot(id.value(), head.revNo(), head.sha256(), enforce, composition, views, changes, null);
    }

    /** Renders deterministic Markdown bytes/text for {@code projectId} and {@code lang} ({@code en} or {@code ko}). */
    public String renderMarkdown(String projectId, @Nullable String lang) {
        return exportRules(projectId, lang).content();
    }

    /** The published rules of {@code projectId} as the document that {@code rules-export} writes, with the revision it shows. */
    public RulesExport exportRules(String projectId, @Nullable String lang) {
        RulesSnapshot rules = readRules(projectId, null, null, true, null, WorkRuleFormat.MARKDOWN.token(), lang, null);
        return new RulesExport(rules.projectId(), rules.rulesRev(), rules.rulesSha256(), WorkRuleMarkdown.parseLang(lang),
                Objects.requireNonNull(rules.markdown(), "markdown"));
    }

    /**
     * Compares {@code document} byte by byte with the export of the published rules of {@code projectId}, in the language that its
     * header names, or in {@code lang} when it has no such header.
     */
    public ExportComparison compareExport(String projectId, byte[] document, @Nullable String lang) {
        RulesExport expected = exportRules(projectId, WorkRuleMarkdown.headerLang(document).orElse(lang));
        int line = WorkRuleMarkdown.firstDiffLine(expected.content().getBytes(StandardCharsets.UTF_8), document);
        return new ExportComparison(expected.projectId(), expected.lang(), line == 0, line);
    }

    /** {@link #compareExport(String, byte[], String)} for a document that a caller sent as text. */
    public ExportComparison compareExport(String projectId, @Nullable String document, @Nullable String lang) {
        if (document == null) {
            throw ValidationException.invalid("content", ValidationReason.REQUIRED);
        }
        return compareExport(projectId, document.getBytes(StandardCharsets.UTF_8), lang);
    }

    /**
     * Dynamically computes {@code rules_notice} entries for the target projects of an MCP write (including replays).
     * Omits projects at rev 0, projects with 0 active rules, and projects already acknowledged at the current rev.
     */
    public List<RuleNotice> noticesFor(@Nullable AuthorId author, @Nullable Collection<String> projectIds) {
        if (author == null || projectIds == null || projectIds.isEmpty()) {
            return List.of();
        }
        TreeSet<String> sorted = new TreeSet<>(projectIds);
        Map<String, Long> ackedByProject = read.latestAckRevsForAuthor(sorted, author.value());
        List<RuleNotice> notices = new ArrayList<>();
        for (String projectId : sorted) {
            Optional<HeadRow> headOpt = read.findHead(projectId);
            if (headOpt.isEmpty()) {
                continue;
            }
            HeadRow head = headOpt.orElseThrow();
            if (head.revNo() <= 0 || read.countActiveRulesInProjectRev(projectId, head.revNo()) == 0) {
                continue;
            }
            Long acked = ackedByProject.get(projectId);
            if (acked == null || acked < head.revNo()) {
                notices.add(new RuleNotice(projectId, head.revNo(), acked));
            }
        }
        return List.copyOf(notices);
    }

    /** Effective head map ({@code project_id -> (rev_no, sha256)}) for catalog project listings. */
    public Map<String, HeadSummary> headSummaries() {
        Map<String, HeadSummary> out = new LinkedHashMap<>();
        read.findAllHeads().forEach((pid, row) -> out.put(pid, new HeadSummary(row.revNo(), row.sha256())));
        return out;
    }

    public record HeadSummary(long revNo, @Nullable String sha256) {
    }

    /** Lists all shared rule sets with their latest revision metadata and linked project count. */
    public List<RuleSetView> listSharedSets() {
        List<SetRow> sets = read.listSharedSets();
        if (sets.isEmpty()) {
            return List.of();
        }
        List<String> setCodes = sets.stream().map(SetRow::setCode).toList();
        Map<String, SetRevRow> latestByCode = read.latestSetRevs(setCodes);
        Map<String, Integer> linkedCounts = read.linkedProjectCountsOfSets(setCodes);
        List<RuleSetView> out = new ArrayList<>(sets.size());
        for (SetRow s : sets) {
            SetRevRow latest = latestByCode.get(s.setCode());
            int linkedCount = linkedCounts.getOrDefault(s.setCode(), 0);
            Long latestRevNo = latest != null ? latest.revNo() : null;
            String latestSha = latest != null ? latest.sha256() : null;
            out.add(new RuleSetView(s.setCode(), s.kind(), s.projectId(), s.name(), s.allProjects(), s.draftRev(),
                    s.state(), s.version(), latestRevNo, latestSha, linkedCount));
        }
        return List.copyOf(out);
    }

    /** Finds a single rule set (PROJECT or SHARED) by code. */
    public RuleSetView findSet(String setCode) {
        SetRow row = read.findSet(setCode)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", setCode)));
        return toSetView(row);
    }

    /** Finds the PROJECT rule set for {@code projectId}. */
    public RuleSetView findProjectSet(String projectId) {
        ProjectId id = ProjectId.of(projectId);
        if (!projects.existsById(id)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", id.value()));
        }
        SetRow row = read.findProjectSet(id.value())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("work_rule_set", id.value())));
        return toSetView(row);
    }

    /** Shared sets explicitly linked to {@code projectId} in link order. */
    public List<LinkedSetView> linkedSetsOfProject(String projectId) {
        List<LinkedSetRow> linksList = read.linkedSetsOfProject(projectId);
        if (linksList.isEmpty()) {
            return List.of();
        }
        List<String> setCodes = linksList.stream().map(LinkedSetRow::setCode).distinct().toList();
        Map<String, SetRow> setsByCode = read.findSets(setCodes);
        Map<String, SetRevRow> latestByCode = read.latestSetRevs(setCodes);
        List<LinkedSetView> out = new ArrayList<>(linksList.size());
        for (LinkedSetRow link : linksList) {
            SetRow s = setsByCode.get(link.setCode());
            if (s != null) {
                SetRevRow latest = latestByCode.get(s.setCode());
                Long latestRevNo = latest != null ? latest.revNo() : null;
                out.add(new LinkedSetView(s.setCode(), s.name(), link.sortOrder(), latestRevNo, s.state()));
            }
        }
        return List.copyOf(out);
    }

    /** Projects linked to a shared rule set. */
    public List<String> linkedProjectsOfSet(String setCode) {
        return read.linkedProjectsOfSet(setCode).stream().map(LinkedSetRow::projectId).toList();
    }

    /** Draft items currently staged for a set. */
    public List<DraftItemView> draftsOfSet(String setCode) {
        return read.draftsOfSet(setCode).stream().map(WorkRulePlanner::toDraftView).toList();
    }

    /** Revision history of a set (newest first). */
    public List<SetRevView> revisionsOfSet(String setCode) {
        return read.setRevisions(setCode).stream()
                .map(r -> new SetRevView(r.setCode(), r.revNo(), r.sha256(), r.publishedBy(), r.publishedAt(),
                        r.reason(), r.delegated()))
                .toList();
    }

    /** Published rules in one specific set revision. */
    public List<RuleItemView> rulesOfSetRev(String setCode, long revNo) {
        return read.rulesOfSetRev(setCode, revNo).stream().map(r -> toRuleView(r, true)).toList();
    }

    /** Diff between two revisions of a set ({@code fromRev} may be 0 to compare from empty). */
    public RuleChanges diffSetRevs(String setCode, long fromRev, long toRev) {
        List<RuleVerRow> before = fromRev <= 0 ? List.of() : read.rulesOfSetRev(setCode, fromRev);
        List<RuleVerRow> after = toRev <= 0 ? List.of() : read.rulesOfSetRev(setCode, toRev);
        return diffRules(before, after, true);
    }

    /** Proposals belonging to {@code setCode} (with stale and owner-only-override flags computed). */
    public List<ProposalView> proposalsOfSet(String setCode, @Nullable WorkRuleProposalState state) {
        return enrichProposals(read.proposalsOfSet(setCode, state));
    }

    /** Proposals submitted under {@code projectId}. */
    public List<ProposalView> proposalsOfProject(String projectId, @Nullable WorkRuleProposalState state) {
        return enrichProposals(read.proposalsOfProject(projectId, state));
    }

    /** Latest acknowledgements per author for {@code projectId}. */
    public List<AckView> acknowledgementsOfProject(String projectId) {
        long currentRev = read.findHead(projectId).map(HeadRow::revNo).orElse(0L);
        List<AckRow> rows = read.latestAcksOfProject(projectId);
        List<AckView> out = new ArrayList<>(rows.size());
        for (AckRow r : rows) {
            out.add(new AckView(r.projectId(), r.authorId(), r.revNo(), r.sha256(), r.ackedAt(),
                    currentRev > 0 && r.revNo() < currentRev));
        }
        return List.copyOf(out);
    }

    /** Counts distinct live-grant authors on {@code projectId} who have not acknowledged the current rules revision. */
    public int unackedAuthorCount(String projectId) {
        long currentRev = read.findHead(projectId).map(HeadRow::revNo).orElse(0L);
        if (currentRev <= 0 || read.countActiveRulesInProjectRev(projectId, currentRev) == 0) {
            return 0;
        }
        Set<String> liveAuthors = grants.liveAuthorsOfProject(ProjectId.of(projectId), clock.instant());
        if (liveAuthors.isEmpty()) {
            return 0;
        }
        Set<String> ackedAuthors = read.ackedAuthorsAtRev(projectId, currentRev);
        int unacked = 0;
        for (String author : liveAuthors) {
            if (!ackedAuthors.contains(author)) {
                unacked++;
            }
        }
        return unacked;
    }

    /** Whether {@code projectId} currently has any live {@link Scope#RULE_PUBLISH} grant. */
    public boolean hasLiveRulePublishGrant(String projectId) {
        return grants.hasLiveScopeOnProject(ProjectId.of(projectId), Scope.RULE_PUBLISH, clock.instant());
    }

    /** Rules with linked violation issues for {@code projectId}. */
    public List<RuleViolationView> violationsOfProject(String projectId) {
        long revNo = read.findHead(projectId).map(HeadRow::revNo).orElse(0L);
        List<RuleVerRow> rules = read.rulesOfProjectRev(projectId, revNo);
        Map<String, List<String>> issuesByRule = links.issuesOfRulesInProject(projectId);
        List<RuleViolationView> out = new ArrayList<>();
        for (RuleVerRow r : rules) {
            List<String> issueIds = issuesByRule.getOrDefault(r.ruleId(), List.of());
            if (!issueIds.isEmpty()) {
                out.add(new RuleViolationView(r.ruleId(), r.setCode(), r.title(), issueIds));
            }
        }
        return List.copyOf(out);
    }

    /** Non-blocking {@code BEFORE_RELEASE} rules checklist for milestone closure screens. */
    public List<RuleItemView> beforeReleaseChecklist(String projectId) {
        return effectiveRules(projectId, publishedRev(projectId)).stream()
                .filter(r -> r.phases().contains(WorkRulePhase.BEFORE_RELEASE)).map(r -> toRuleView(r, true)).toList();
    }

    /** The published revision of the rules of the project; 0 when nothing was published. */
    private long publishedRev(String projectId) {
        return read.findHead(projectId).map(HeadRow::revNo).orElse(0L);
    }

    /** The rules of a published revision that no other rule of it overrides; none for revision 0. */
    private List<RuleVerRow> effectiveRules(String projectId, long revNo) {
        if (revNo <= 0) {
            return List.of();
        }
        List<RuleVerRow> all = read.rulesOfProjectRev(projectId, revNo);
        Set<String> overridden = overriddenRuleIds(all, RuleVerRow::ruleId, RuleVerRow::overridesRuleId);
        return all.stream().filter(r -> !overridden.contains(r.ruleId())).toList();
    }

    /**
     * Builds the rule check status table ({@code PASS}, {@code NA}, {@code STALE_VER}, {@code MISSING}, {@code WAIVED})
     * for a verification record or target detail view.
     */
    public List<RuleCheckRow> ruleCheckTable(String projectId, @Nullable DeliverableTarget targetEntity,
            @Nullable String targetId, @Nullable String verificationId) {
        long revNo = publishedRev(projectId);
        List<RuleVerRow> required = effectiveRules(projectId, revNo).stream()
                .filter(r -> r.level() == WorkRuleLevel.MUST
                        && r.phases().contains(WorkRulePhase.BEFORE_COMPLETE)
                        && (r.role() == WorkRuleRole.AUTHOR || r.role() == WorkRuleRole.ALL))
                .toList();
        if (required.isEmpty()) {
            return List.of();
        }

        List<VerificationRepository.Item> items = verificationId == null ? List.of()
                : verifications.items(verificationId);
        Set<String> waivedRuleIds = new LinkedHashSet<>();
        if (targetEntity != null && targetId != null) {
            for (WaiverRow waiver : read.waiversOfTarget(targetEntity, targetId)) {
                if (waiver.rulesRev() == revNo) {
                    for (String token : waiver.missingRules().split(",")) {
                        String trimmed = token.trim();
                        int at = trimmed.indexOf('@');
                        waivedRuleIds.add(at >= 0 ? trimmed.substring(0, at) : trimmed);
                    }
                }
            }
        }
        return checkRows(required, items, waivedRuleIds);
    }

    /** One row for each required rule: passed or not applicable in the record, waived, checked in an older version, or missing. */
    private static List<RuleCheckRow> checkRows(List<RuleVerRow> required, List<VerificationRepository.Item> items,
            Set<String> waivedRuleIds) {
        List<RuleCheckRow> rows = new ArrayList<>(required.size());
        for (RuleVerRow rule : required) {
            VerificationRepository.Item matchedCurrent = null;
            VerificationRepository.Item matchedStale = null;
            for (VerificationRepository.Item it : items) {
                if (!Objects.equals(rule.ruleId(), it.ruleId())) {
                    continue;
                }
                if (Objects.equals(rule.verNo(), it.ruleVerNo())
                        && (it.outcome() == CheckOutcome.PASS || it.outcome() == CheckOutcome.NA)) {
                    matchedCurrent = it;
                    break;
                }
                if (matchedStale == null) {
                    matchedStale = it;
                }
            }
            if (matchedCurrent != null) {
                WorkRuleCheckStatus status = matchedCurrent.outcome() == CheckOutcome.PASS
                        ? WorkRuleCheckStatus.PASS : WorkRuleCheckStatus.NA;
                rows.add(new RuleCheckRow(rule.ruleId(), rule.verNo(), rule.title(), rule.level(),
                        status.token(), matchedCurrent.ruleVerNo(), matchedCurrent.actual()));
            } else if (waivedRuleIds.contains(rule.ruleId())) {
                rows.add(new RuleCheckRow(rule.ruleId(), rule.verNo(), rule.title(), rule.level(),
                        WorkRuleCheckStatus.WAIVED.token(),
                        matchedStale == null ? null : matchedStale.ruleVerNo(), null));
            } else if (matchedStale != null) {
                rows.add(new RuleCheckRow(rule.ruleId(), rule.verNo(), rule.title(), rule.level(),
                        WorkRuleCheckStatus.STALE_VER.token(),
                        matchedStale.ruleVerNo(), matchedStale.actual()));
            } else {
                rows.add(new RuleCheckRow(rule.ruleId(), rule.verNo(), rule.title(), rule.level(),
                        WorkRuleCheckStatus.MISSING.token(), null, null));
            }
        }
        return List.copyOf(rows);
    }

    /**
     * Returns the set of rule IDs overridden by another rule present in {@code rules}: the one rule of overriding, for the
     * reads and the completion gate alike. The rows are read through {@code ruleId} and {@code overridesRuleId}, so no
     * caller hands a row of the repository across the package.
     */
    public static <R> Set<String> overriddenRuleIds(Collection<R> rules, Function<R, String> ruleId,
            Function<R, @Nullable String> overridesRuleId) {
        Set<String> present = new LinkedHashSet<>();
        for (R r : rules) {
            present.add(ruleId.apply(r));
        }
        Set<String> overridden = new LinkedHashSet<>();
        for (R r : rules) {
            String overrides = overridesRuleId.apply(r);
            if (overrides != null && present.contains(overrides)) {
                overridden.add(overrides);
            }
        }
        return overridden;
    }

    List<ProposalView> enrichProposals(List<ProposalRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> targetRuleIds = new LinkedHashSet<>();
        Set<String> overrideRuleIds = new LinkedHashSet<>();
        for (ProposalRow p : rows) {
            if (p.targetRuleId() != null) {
                targetRuleIds.add(p.targetRuleId());
            }
            if (p.overridesRuleId() != null) {
                overrideRuleIds.add(p.overridesRuleId());
            }
        }
        Map<String, RuleRow> targetRules = targetRuleIds.isEmpty() ? Map.of() : read.findRules(targetRuleIds);
        Map<String, RuleVerRow> targetLatestVers = targetRules.isEmpty()
                ? Map.of()
                : read.findLatestRuleVers(targetRules.keySet());
        for (RuleVerRow ver : targetLatestVers.values()) {
            if (ver.overridesRuleId() != null) {
                overrideRuleIds.add(ver.overridesRuleId());
            }
        }
        Map<String, RuleRow> overrideRules = new LinkedHashMap<>();
        Set<String> missingOverrideIds = new LinkedHashSet<>();
        for (String ovrId : overrideRuleIds) {
            RuleRow loaded = targetRules.get(ovrId);
            if (loaded != null) {
                overrideRules.put(ovrId, loaded);
            } else {
                missingOverrideIds.add(ovrId);
            }
        }
        if (!missingOverrideIds.isEmpty()) {
            overrideRules.putAll(read.findRules(missingOverrideIds));
        }
        List<ProposalView> out = new ArrayList<>(rows.size());
        for (ProposalRow p : rows) {
            Long currentVer = null;
            boolean stale = false;
            boolean ownerOnlyOverride = false;
            if (p.targetRuleId() != null) {
                RuleRow rule = targetRules.get(p.targetRuleId());
                if (rule != null) {
                    currentVer = rule.verNo();
                    stale = p.baseVerNo() != null && !Objects.equals(p.baseVerNo(), currentVer);
                    RuleVerRow ver = targetLatestVers.get(rule.ruleId());
                    if (ver != null && ver.overridesRuleId() != null) {
                        RuleRow ovrTarget = overrideRules.get(ver.overridesRuleId());
                        if (ovrTarget != null && !Objects.equals(ovrTarget.setCode(), p.setCode())) {
                            ownerOnlyOverride = true;
                        }
                    }
                }
            }
            if (!ownerOnlyOverride && p.overridesRuleId() != null) {
                RuleRow ovrTarget = overrideRules.get(p.overridesRuleId());
                if (ovrTarget != null && !Objects.equals(ovrTarget.setCode(), p.setCode())) {
                    ownerOnlyOverride = true;
                }
            }
            out.add(new ProposalView(p.proposalId(), p.projectId(), p.setCode(), p.action(), p.targetRuleId(),
                    p.baseVerNo(), currentVer, stale, ownerOnlyOverride, p.level(),
                    p.phases(), p.role(),
                    p.kindCode(), p.adrRef(), p.sourceQuote(), p.overridesRuleId(), p.title(), p.body(), p.reason(),
                    p.state(), p.proposedBy(), p.proposedAt(), p.decidedBy(), p.decidedAt(), p.decisionReason(),
                    p.version()));
        }
        return List.copyOf(out);
    }

    private RuleSetView toSetView(SetRow s) {
        return setView(read, s);
    }

    /** The rule set with its published revision and the number of projects that it reaches by a link of its own. */
    static RuleSetView setView(WorkRuleReadRepository read, SetRow s) {
        Optional<SetRevRow> latest = read.latestSetRev(s.setCode());
        int linkedCount = s.kind() == WorkRuleSetKind.SHARED ? read.linkedProjectsOfSet(s.setCode()).size() : 1;
        Long latestRevNo = latest.isPresent() ? latest.orElseThrow().revNo() : null;
        String latestSha = latest.isPresent() ? latest.orElseThrow().sha256() : null;
        return new RuleSetView(s.setCode(), s.kind(), s.projectId(), s.name(), s.allProjects(), s.draftRev(),
                s.state(), s.version(), latestRevNo, latestSha, linkedCount);
    }

    private static List<RuleVerRow> filterRules(List<RuleVerRow> rules, @Nullable WorkRulePhase phase,
            @Nullable WorkRuleRole role) {
        if (phase == null && role == null) {
            return rules;
        }
        List<RuleVerRow> out = new ArrayList<>();
        for (RuleVerRow r : rules) {
            if (phase != null && !r.phases().contains(phase)) {
                continue;
            }
            if (role != null) {
                boolean matches = role == WorkRuleRole.ALL
                        ? r.role() == WorkRuleRole.ALL
                        : (r.role() == role || r.role() == WorkRuleRole.ALL);
                if (!matches) {
                    continue;
                }
            }
            out.add(r);
        }
        return out;
    }

    private static RuleChanges diffRules(List<RuleVerRow> before, List<RuleVerRow> after, boolean withText) {
        Map<String, RuleVerRow> prevById = new LinkedHashMap<>();
        for (RuleVerRow r : before) {
            prevById.put(r.ruleId(), r);
        }
        Map<String, RuleVerRow> nextById = new LinkedHashMap<>();
        for (RuleVerRow r : after) {
            nextById.put(r.ruleId(), r);
        }
        List<RuleItemView> added = new ArrayList<>();
        List<RuleChangePair> changed = new ArrayList<>();
        List<RuleItemView> retired = new ArrayList<>();
        for (RuleVerRow cur : after) {
            RuleVerRow prev = prevById.get(cur.ruleId());
            if (prev == null) {
                added.add(toRuleView(cur, withText));
            } else if (prev.verNo() != cur.verNo()) {
                changed.add(new RuleChangePair(cur.ruleId(), prev.verNo(), cur.verNo(), toRuleView(cur, withText)));
            }
        }
        for (RuleVerRow prev : before) {
            if (!nextById.containsKey(prev.ruleId())) {
                retired.add(toRuleView(prev, withText));
            }
        }
        return new RuleChanges(added, changed, retired);
    }

    private static RuleItemView toRuleView(RuleVerRow r, boolean withText) {
        return new RuleItemView(r.ruleId(), r.setCode(), r.verNo(), r.level(), r.phases(), r.role(), r.kindCode(),
                r.sortOrder(), r.title(), withText ? r.body() : null, r.adrRef(),
                withText ? r.sourceQuote() : null, r.overridesRuleId(), r.createdBy(), r.createdAt());
    }

    private static WorkRuleMarkdown.RuleRow toMarkdownRule(RuleVerRow r) {
        return new WorkRuleMarkdown.RuleRow(r.ruleId(), r.setCode(), r.verNo(), r.level(), r.phases(), r.role(),
                r.kindCode(), r.sortOrder(), r.title(), r.body(), r.adrRef(), r.sourceQuote(), r.overridesRuleId());
    }
}
