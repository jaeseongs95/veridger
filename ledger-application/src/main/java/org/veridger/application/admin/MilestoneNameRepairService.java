// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * Gives every milestone a name that the milestone name rule ({@link TextRule#MILESTONE_NAME}) can address. Every read and write
 * of the ledger finds a milestone by its name after it normalises the name it was given (stripped, at most 100 characters), so a
 * stored name that is not in that form can never be found, filtered, renamed or given a release criterion. The schema upgrade
 * that unified project versions and milestones carried names of earlier releases as they were: version names of up to 120
 * characters, and release criterion milestone names with leading or trailing white space or of white space only.
 *
 * <p>The repair is deterministic: per project (in the order of the locks, {@link LockOrder#PROJECT}), the names that already
 * hold stay as they are; each other milestone (in the order of its id) gets its name stripped and cut to the limit,
 * {@value #BLANK_NAME} when nothing is left, and a suffix {@code " (n)"} with the lowest n from 2 that makes it unique in the
 * project. The criteria of a renamed milestone get the
 * new name too (as an owner rename does), and every rename is one {@link OwnerAction#MILESTONE_RENAMED} row of the owner's audit
 * trail whose detail keeps the milestone id and the old name, so no name is lost. A second run finds nothing to do.
 *
 * <p>The operator's {@code migrate} runs it after the schema files; one transaction in the order of the locks of every owner
 * command: all projects to repair are pinned first (in {@link LockOrder#PROJECT}), their names are read again and changed, and
 * the rows of the audit trail, which take the counter of its ids, are written last.
 */
@Service
@Transactional
public class MilestoneNameRepairService {

    /** The name of a milestone whose old name was white space only. */
    static final String BLANK_NAME = "milestone";

    /** One rename: the project, the milestone id, the old and the new name. */
    public record Renamed(String projectId, String milestoneId, String oldName, String newName) {
    }

    private final MilestoneRepository milestones;
    private final ProjectPinner projectPinner;
    private final OwnerAuditWriter audit;

    public MilestoneNameRepairService(MilestoneRepository milestones, ProjectPinner projectPinner, OwnerAuditWriter audit) {
        this.milestones = milestones;
        this.projectPinner = projectPinner;
        this.audit = audit;
    }

    /** Renames every milestone whose name the rule cannot address and returns the renames, in order; empty when none. */
    public List<Renamed> repair(OwnerIdentity actor) {
        List<ProjectId> targets = milestones.projectsWithMilestones().stream()
                .filter(project -> !milestones.list(List.of(project), true).stream()
                        .allMatch(row -> TextRule.MILESTONE_NAME.isNormalized(row.name())))
                .map(ProjectId::of)
                .sorted(LockOrder.PROJECT)
                .toList();
        // the order of the locks: every project first (sorted, as every other path pins them), the counter of the audit trail
        // last; pinning the next project while the counter is held would wait in the opposite order of an owner command
        targets.forEach(projectPinner::pin);
        List<Renamed> renamed = new ArrayList<>();
        for (ProjectId project : targets) {
            renamed.addAll(repairProject(project.value()));
        }
        Map<String, List<String>> details = new LinkedHashMap<>();
        for (Renamed rename : renamed) {
            details.computeIfAbsent(rename.projectId(), _ -> new ArrayList<>())
                    .add("milestone_id=" + rename.milestoneId() + " old_name=\"" + rename.oldName() + "\" new_name=\""
                            + rename.newName() + "\"");
        }
        details.forEach((project, lines) -> audit.recordAll(actor, OwnerAction.MILESTONE_RENAMED, project, lines));
        return List.copyOf(renamed);
    }

    private List<Renamed> repairProject(String project) {
        List<MilestoneRepository.Entry> rows = new ArrayList<>(milestones.list(List.of(project), true));
        rows.sort(Comparator.comparing(MilestoneRepository.Entry::id));
        Set<String> taken = new HashSet<>();
        for (MilestoneRepository.Entry row : rows) {
            if (TextRule.MILESTONE_NAME.isNormalized(row.name())) {
                taken.add(row.name());
            }
        }
        List<Renamed> renamed = new ArrayList<>();
        for (MilestoneRepository.Entry row : rows) {
            if (TextRule.MILESTONE_NAME.isNormalized(row.name())) {
                continue;
            }
            String name = uniqueName(normalized(row.name()), taken);
            taken.add(name);
            milestones.update(project, row.id(), name, row.description());
            renamed.add(new Renamed(project, row.id(), row.name(), name));
        }
        return renamed;
    }

    /**
     * The name the rule addresses: without the characters the visible-text policy refuses in one line ({@link VisibleText}),
     * stripped of invisible edges and cut to the limit of the rule (stripped again after the cut), or {@value #BLANK_NAME}
     * when nothing visible is left.
     */
    static String normalized(@Nullable String name) {
        StringBuilder kept = new StringBuilder();
        (name == null ? "" : name).codePoints()
                .filter(cp -> VisibleText.firstDisallowed(Character.toString(cp), false) < 0)
                .forEach(kept::appendCodePoint);
        String stripped = VisibleText.stripEdges(kept.toString());
        if (!VisibleText.hasVisibleGlyph(stripped)) {
            return BLANK_NAME;
        }
        return cut(stripped, TextRule.MILESTONE_NAME.max());
    }

    /** The base when no other milestone of the project has it, else the base with the lowest free suffix {@code " (n)"}. */
    static String uniqueName(String base, Set<String> taken) {
        if (!taken.contains(base)) {
            return base;
        }
        for (int n = 2;; n++) {
            String suffix = " (" + n + ")";
            String candidate = cut(base, TextRule.MILESTONE_NAME.max() - suffix.length()) + suffix;
            if (!taken.contains(candidate)) {
                return candidate;
            }
        }
    }

    /** The first {@code max} code points of a text that does not start with white space, stripped at the end again. */
    private static String cut(String text, int max) {
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return VisibleText.stripEdges(text.substring(0, text.offsetByCodePoints(0, max)));
    }
}
