// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.GrantPresetService.DeleteCommand;
import org.veridger.application.admin.GrantPresetService.UpdateCommand;
import org.veridger.application.admin.GrantScreens;
import org.veridger.application.admin.GrantScreens.Access;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.Shown;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The session-centric access control console ({@code /grants}): a list of the sessions beside the detail of the selected one,
 * grants, per-project scope synchronization, revocations and the deletion of a session.
 *
 * <p>Every state-changing endpoint requires an authenticated owner session (plus Spring Security CSRF protection) and
 * records the signed-in owner in {@code owner_audit}. Each form carries the address of the list page it was sent from
 * ({@code returnTo}); the answer goes back to that page of the list only (see {@link GrantsFilter#returnedTo}), and a
 * refusal shows that page again with the form as it was typed.
 */
@Controller
@RequiredArgsConstructor
public class GrantsController {

    /**
     * Issues project grants using split host/sessionId UI fields or a combined {@code <host>:<session_id>} author;
     * {@code shownAlias} is the {@link Shown} of the alias that the form was filled from, {@code returnTo} the list page it was
     * sent from.
     */
    public record AuthorGrantForm(@Nullable String author, @Nullable String host, @Nullable String customHost, @Nullable String sessionId, @Nullable String project,
            @Nullable List<String> scopes, @Nullable String expiresAt, @Nullable String note, @Nullable String alias,
            @Nullable String shownAlias, @Nullable String returnTo) {

        public @Nullable String resolvedAuthor() {
            return SessionAuthorInput.resolve(host, customHost, sessionId, author);
        }

        public SessionAuthorInput.Split split(List<String> knownHosts) {
            if (sessionId != null && !sessionId.isBlank() && host != null && !host.isBlank()) {
                return new SessionAuthorInput.Split(host, customHost == null ? "" : customHost, sessionId);
            }
            if (author != null && !author.isBlank()) {
                return SessionAuthorInput.split(author, knownHosts);
            }
            if (sessionId != null && !sessionId.isBlank()) {
                return new SessionAuthorInput.Split(SessionAuthorInput.defaultHost(knownHosts),
                        customHost == null ? "" : customHost, sessionId);
            }
            return SessionAuthorInput.split(author, knownHosts);
        }
    }

    /**
     * Revokes the grants of a session (the author of the selected session), of one project when {@code project} is given,
     * of one scope of it when {@code scope} is given too.
     */
    public record RevokeForm(@Nullable String author, @Nullable String project, @Nullable String scope, @Nullable String returnTo) {
    }

    /**
     * Synchronizes the active scopes of one author on one project in a single transaction; {@code shownGrants} names the grants
     * that the form was filled from.
     */
    public record SyncForm(@Nullable String author, @Nullable String project, @Nullable List<String> scopes, @Nullable String expiresAt, @Nullable String note,
            @Nullable String shownGrants, @Nullable String returnTo) {
    }

    /** Gives a session another name; {@code shownAlias} is the {@link Shown} of the one that the form was filled from. */
    public record AliasForm(@Nullable String author, @Nullable String alias, @Nullable String shownAlias, @Nullable String returnTo) {
    }

    /** Deletes the latest generation of a session once {@code confirmName} is its name. */
    public record DeleteSessionForm(@Nullable String author, long sessionNo, @Nullable String confirmName, @Nullable String returnTo) {
    }

    /** Creates or edits a reusable custom permission preset. */
    public record PresetForm(@Nullable String presetId, @Nullable Long version, @Nullable String name, @Nullable String description, @Nullable List<String> scopes,
            @Nullable Integer defaultExpiryDays, @Nullable String returnTo) {

        public boolean isEdit() {
            return presetId != null && !presetId.isBlank();
        }

        public long expectedVersion() {
            return version == null ? 0L : version;
        }
    }

    /** Deletes a reusable custom permission preset with optimistic version check. */
    public record DeletePresetForm(@Nullable String presetId, @Nullable Long version, @Nullable String name, @Nullable String returnTo) {

        public long expectedVersion() {
            return version == null ? 0L : version;
        }
    }

    /** The inputs of the forms by the wire path of the failure; the page holds all forms, so each has input names of its own. */
    static final Map<String, String> AUTHOR_INPUTS = Map.of("session_alias", "authorAlias", "expires_at",
            "authorExpiresAt", "grant_note", "authorNote", "project", "authorProject", "scopes", "authorScopes");
    static final Map<String, String> SYNC_INPUTS = Map.of("expires_at", "syncExpiresAt", "grant_note", "syncNote",
            "scopes", "syncScopes");
    static final Map<String, String> ALIAS_INPUTS = Map.of("session_alias", "alias");
    static final Map<String, String> PRESET_INPUTS = Map.of("name", "presetName", "description",
            "presetDescription", "default_expiry_days", "presetExpiryDays", "scopes", "presetScopes",
            AdminHttpExceptionAdvice.TAKEN_VALUE, "presetName");

    private final GrantScreens grants;
    private final GrantPages grantPages;
    private final Pages pages;

    /**
     * The service takes null as "keep the expiry and the note", so one that the owner emptied must not become null here as it
     * does in the other forms: the change would be left out and reported as nothing to save.
     */
    @InitBinder("syncForm")
    void keepEmptyTexts(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(false));
    }

    @GetMapping("/grants")
    ModelAndView page(@ModelAttribute("filter") GrantsFilter filter) {
        return pages.page("grants", grantPages.page(filter, grants.page(filter.narrowing())));
    }

    /** Issues the grants and goes back to the list with the session selected. */
    @PostMapping("/grants/author")
    String grantAuthor(@ModelAttribute AuthorGrantForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        String author = form.resolvedAuthor();
        grants.grant(new GrantCommand(author, form.project(), form.scopes(), form.expiresAt(), form.note()),
                form.alias(), form.shownAlias(), shown.narrowing(), actor,
                recovery(request, shown, AUTHOR_INPUTS, "authorGrantForm", form));
        flash.addFlashAttribute("flashKey", "flash.grantIssued");
        flash.addFlashAttribute("focusTarget", GrantPages.editButton(form.project()));
        return redirect(shown.selecting(author));
    }

    @PostMapping("/grants/alias")
    String rename(@ModelAttribute AliasForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.rename(form.author(), form.alias(), form.shownAlias(), shown.narrowing(), actor,
                recovery(request, shown, ALIAS_INPUTS, "aliasForm", form));
        flash.addFlashAttribute("flashKey", "flash.sessionAliasSaved");
        flash.addFlashAttribute("focusTarget", GrantPages.ALIAS_BUTTON);
        return redirect(shown);
    }

    @PostMapping("/grants/sync")
    String sync(@ModelAttribute SyncForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        SyncResult result = grants.sync(
                new SyncCommand(form.author(), form.project(), form.scopes(), form.expiresAt(), form.note(), form.shownGrants()),
                shown.narrowing(), actor, recovery(request, shown, SYNC_INPUTS, "syncForm", form));
        flash.addFlashAttribute("flashKey", FlashKeys.grantSync(result));
        flash.addFlashAttribute("focusTarget", GrantPages.editButton(form.project()));
        return redirect(shown);
    }

    @PostMapping("/grants/revoke")
    String revoke(@ModelAttribute RevokeForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.revoke(new RevokeCommand(form.author(), form.project(), form.scope()), shown.narrowing(), actor,
                recovery(request, shown, Map.of(), "revokeGrantForm", form));
        flash.addFlashAttribute("flashKey", "flash.grantRevoked");
        flash.addFlashAttribute("focusTarget", GrantPages.DETAIL_HEADING);
        return redirect(shown);
    }

    /** Deletes the session and goes back to the list without a selected session. */
    @PostMapping("/grants/session/delete")
    String deleteSession(@ModelAttribute DeleteSessionForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.deleteSession(form.author(), form.sessionNo(), form.confirmName(), shown.narrowing(), actor,
                recovery(request, shown, Map.of(), "deleteSessionForm", form));
        flash.addFlashAttribute("flashKey", "flash.sessionDeleted");
        flash.addFlashAttribute("focusTarget", GrantPages.LIST_HEADING);
        return redirect(shown.selecting(null));
    }

    /** Creates a custom reusable permission preset (copy-on-apply; never alters existing grants). */
    @PostMapping("/grants/presets")
    String createPreset(@ModelAttribute PresetForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.createPreset(
                new CreateCommand(form.name(), form.description(), form.scopes(), form.defaultExpiryDays()),
                shown.narrowing(), actor, recovery(request, shown, PRESET_INPUTS, "presetForm", form));
        flash.addFlashAttribute("flashKey", "flash.presetCreated");
        flash.addFlashAttribute("focusTarget", GrantPages.PRESETS_BUTTON);
        return redirect(shown);
    }

    /** Edits an existing custom reusable permission preset with optimistic version locking. */
    @PostMapping("/grants/presets/edit")
    String updatePreset(@ModelAttribute PresetForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.updatePreset(
                new UpdateCommand(form.presetId(), form.expectedVersion(), form.name(), form.description(),
                        form.scopes(), form.defaultExpiryDays()),
                shown.narrowing(), actor, recovery(request, shown, PRESET_INPUTS, "presetForm", form));
        flash.addFlashAttribute("flashKey", "flash.presetUpdated");
        flash.addFlashAttribute("focusTarget", GrantPages.PRESETS_BUTTON);
        return redirect(shown);
    }

    /** Deletes an existing custom reusable permission preset without altering existing grants. */
    @PostMapping("/grants/presets/delete")
    String deletePreset(@ModelAttribute DeletePresetForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        GrantsFilter shown = GrantsFilter.returnedTo(form.returnTo());
        grants.deletePreset(new DeleteCommand(form.presetId(), form.expectedVersion()), shown.narrowing(), actor,
                recovery(request, shown, Map.of(), "deletePresetForm", form));
        flash.addFlashAttribute("flashKey", "flash.presetDeleted");
        flash.addFlashAttribute("focusTarget", GrantPages.PRESETS_BUTTON);
        return redirect(shown);
    }

    private static String redirect(GrantsFilter shown) {
        return "redirect:" + shown.href();
    }

    /** The page a refusal shows again: the page the form was sent from, with the form as it was typed under its name. */
    private FailurePage<Access> recovery(HttpServletRequest request, GrantsFilter shown, Map<String, String> inputs,
            String formKey, Object form) {
        return pages.failureFrom(request, "grants", inputs, access -> grantPages.recovery(shown, formKey, form, access));
    }
}
