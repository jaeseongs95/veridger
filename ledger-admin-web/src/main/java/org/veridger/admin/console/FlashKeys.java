// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.List;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.MilestoneWorkspaceScreens.CasesLinked;
import org.veridger.application.admin.MilestoneTab;
import org.veridger.application.admin.MilestoneService.BulkStatusResult;
import org.veridger.application.admin.PurposeScreens;
import org.veridger.application.admin.WorkRuleScreens.SavedRule;
import org.veridger.application.attachment.AttachmentLocations.Change;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;

/**
 * The message a page of the console shows after an operation, chosen from what the operation answered. The choice is of
 * presentation (which sentence tells the owner what happened); whether the operation did anything, and what, is the answer of the
 * service. The handler of the operation calls these after its one call of the service.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class FlashKeys {

    record FlashMessage(String key, List<Object> args) {
        static FlashMessage of(String key) {
            return new FlashMessage(key, List.of());
        }
    }

    static void apply(RedirectAttributes flash, FlashMessage message) {
        flash.addFlashAttribute("flashKey", message.key());
        if (!message.args().isEmpty()) {
            flash.addFlashAttribute("flashArgs", message.args().toArray());
        }
    }

    /**
     * Where a form goes once its operation is done: the page {@code address} of the console, which shows {@code message}. A
     * {@code {name}} of the address is filled in from the attributes of {@code flash} or from the path of the request.
     */
    static String redirect(RedirectAttributes flash, FlashMessage message, String address) {
        apply(flash, message);
        return "redirect:" + address;
    }

    /** As {@link #redirect(RedirectAttributes, FlashMessage, String)} for a message without arguments. */
    static String redirect(RedirectAttributes flash, String key, String address) {
        return redirect(flash, FlashMessage.of(key), address);
    }

    static FlashMessage milestoneStatus(BulkStatusResult result) {
        int changed = result.changed().size();
        if (changed == 0) {
            return FlashMessage.of("milestones.statusUnchanged");
        }
        if (result.unchangedCount() > 0) {
            String key = switch (result.status()) {
                case ACTIVE -> "milestones.bulkStatusPartial.ACTIVE";
                case CLOSED -> "milestones.bulkStatusPartial.CLOSED";
                case ARCHIVED -> "milestones.bulkStatusPartial.ARCHIVED";
            };
            return new FlashMessage(key, List.of(changed, result.unchangedCount()));
        }
        if (changed == 1) {
            return FlashMessage.of("milestones.statusSaved");
        }
        String key = switch (result.status()) {
            case ACTIVE -> "milestones.bulkStatusSaved.ACTIVE";
            case CLOSED -> "milestones.bulkStatusSaved.CLOSED";
            case ARCHIVED -> "milestones.bulkStatusSaved.ARCHIVED";
        };
        return new FlashMessage(key, List.of(changed));
    }

    static FlashMessage linkedCases(String key, CasesLinked result) {
        return new FlashMessage(key, List.of(result.linkedCount(), result.skippedCount()));
    }

    static String milestoneSingleStatus(boolean changed) {
        return changed ? "milestones.statusSaved" : "milestones.statusUnchanged";
    }

    static String milestoneTab(String raw) {
        return MilestoneTab.orActive(raw);
    }

    static FlashMessage rulePublished(PublishResult result) {
        return new FlashMessage("rules.flash.published",
                List.of(result.setCode(), result.setRevNo(), result.affectedProjects().size(), named(result.affectedProjects())));
    }

    /** A rule that took effect is told with its projects; one that was gathered is told as a saved draft. */
    static FlashMessage ruleSaved(SavedRule saved) {
        PublishResult published = saved.published();
        return published == null ? FlashMessage.of("rules.flash.draftSaved") : rulePublished(published);
    }

    /** What the owner decided on a purpose, with its identifier. */
    static FlashMessage purposeDecided(PurposeScreens.Decided decided) {
        String key = switch (decided.action()) {
            case CONFIRM -> "purposes.decided.confirm";
            case REFUSE -> "purposes.decided.refuse";
            case RETIRE -> "purposes.decided.retire";
            case PROPOSE, PROPOSE_RETIRE -> throw new IllegalStateException("Not a decision of the owner: " + decided.action());
        };
        return new FlashMessage(key, List.of(decided.id()));
    }

    static FlashMessage ruleProposalDecided(@Nullable PublishResult published) {
        return published == null ? FlashMessage.of("rules.flash.proposalDecided") : rulePublished(published);
    }

    static FlashMessage ruleReverted(RevertResult result) {
        return new FlashMessage("rules.flash.reverted",
                List.of(result.targetRevNo(), result.deletedDrafts(), result.createdDrafts()));
    }

    static FlashMessage ruleAllProjectsToggled(boolean enabled, List<AffectedProjectRev> affected) {
        return new FlashMessage(enabled ? "rules.flash.allProjectsOn" : "rules.flash.allProjectsOff",
                List.of(affected.size(), named(affected)));
    }

    /** The projects with their new revision, or 0 when there is none. */
    private static String named(List<AffectedProjectRev> affected) {
        return affected.isEmpty() ? "0" : affected.stream()
                .map(p -> p.projectId() + " (rev " + p.rulesRev() + ")").collect(Collectors.joining(", "));
    }

    /**
     * Goes to {@code address} after the owner changed a status: the page says so, and it also names the
     * required work rules that the completion went past.
     */
    static String afterOwnerStatusChange(RedirectAttributes flash, List<MissingRule> unchecked, String address) {
        if (!unchecked.isEmpty()) {
            String summary = unchecked.stream()
                    .map(m -> m.ruleId() + " v" + m.verNo() + " (" + m.title() + ")")
                    .collect(Collectors.joining(", "));
            flash.addFlashAttribute("flashWarningKey", "status.rulesUncheckedWarning");
            flash.addFlashAttribute("flashWarningArgs", new Object[] {unchecked.size(), summary});
        }
        return redirect(flash, "status.changed", address);
    }

    /** What a synchronization of the scopes of a session did: nothing, or something. */
    static String grantSync(SyncResult result) {
        return result.added() + result.revoked() + result.changed() == 0 ? "flash.grantUnchanged" : "flash.grantSynced";
    }

    /** The sentence of the choice of the place of the new attachment files. */
    static String storageChoice(Change result) {
        return switch (result) {
            case SAVED -> "attachments.storage.saved";
            case UNCHANGED -> "attachments.storage.unchanged";
            case NOT_ALLOWED -> "attachments.storage.not_allowed";
            case UNAVAILABLE -> "attachments.storage.unavailable";
            case OVERLAPPING -> "attachments.storage.overlapping";
            case INVALID_NAME -> "attachments.storage.invalid_name";
            case NOT_EMPTY -> "attachments.storage.not_empty";
        };
    }

    /**
     * The sentence of the making of a place for new attachment files by its name. A place that cannot be used has a sentence
     * of its own here: the server makes the folder of a new place, so the person is asked for another name, not to check that
     * a folder exists.
     */
    static String storageCreation(Change result) {
        return switch (result) {
            case SAVED -> "attachments.storage.created";
            case UNAVAILABLE -> "attachments.storage.new.unavailable";
            default -> storageChoice(result);
        };
    }

    /** Whether a choice or a creation of a place left the place saved (it was saved, or it was the place already). */
    static boolean storageSaved(Change result) {
        return result == Change.SAVED || result == Change.UNCHANGED;
    }

    /** The form of the attachments page that chose a prepared place; its sentence is shown in the storage card. */
    static final String STORAGE_SELECT_FORM = "select";

    /** The form of the attachments page that made a place by its name. */
    static final String STORAGE_CREATE_FORM = "create";

    /** The place as it was typed or chosen when it was refused, so that the page shows it again; none when it was saved. */
    static @Nullable String rejectedPlace(Change result, @Nullable String place) {
        return storageSaved(result) ? null : place;
    }

    /** The fingerprint that a refused form carried, so that the page keeps it; none when the form was saved. */
    static @Nullable String rejectedShown(boolean saved, @Nullable String shown) {
        return saved ? null : shown;
    }

    /**
     * Where a form of the attachments page goes back to, at what came of it, so that a browser shows it also without a script:
     * a saved form at its result, a refused one at its input marked as wrong. The browser brings the element of the fragment
     * into view and gives it the focus; the page keeps room above a wrong input for the alert of its form.
     */
    static String attachmentsAt(boolean saved, String result, String input) {
        return "redirect:/attachments#" + (saved ? result : input);
    }

    /** The size limit of the file list as it was typed when it was refused, so that the page shows it again; none when saved. */
    static @Nullable Integer rejectedLimit(boolean saved, @Nullable Integer limit) {
        return saved ? null : limit;
    }
}
