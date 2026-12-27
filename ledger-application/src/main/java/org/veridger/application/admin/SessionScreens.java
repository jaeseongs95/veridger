// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.AdminSessionService.SessionPolicy;
import org.veridger.application.admin.AdminSessionService.SessionsOverview;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AdminSessionTtlUnit;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;

/**
 * Presentation adapter for the {@code /sessions} administration screen: current expiration policy, active owner
 * session list, and inline form recovery on validation failures.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class SessionScreens {

    /** The lifetime as typed; {@code shown} is the {@link Shown} of the one that the page showed. */
    public record PolicyForm(@Nullable String ttlValue, @Nullable String ttlUnit, @Nullable String shown) {
    }

    private final AdminSessionService sessions;

    @Transactional(readOnly = true)
    public PageModel page(@Nullable String currentFamilyId) {
        return PageModel.of(model(currentFamilyId, null));
    }

    /**
     * Sets the absolute session lifetime from the form. A lower limit ends at once every session older than it, which may be
     * the caller's own: the answer says so, and the caller then ends its server session and cookies in the same response.
     *
     * @return whether the caller's session family has ended under the new policy
     */
    public boolean updatePolicy(PolicyForm form, @Nullable String currentFamilyId, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(currentFamilyId, form)));
        if (VisibleText.token(form.ttlValue()).isEmpty()) {
            throw ValidationException.invalid("ttlValue", ValidationReason.REQUIRED);
        }
        int parsed;
        try {
            parsed = Integer.parseInt(VisibleText.token(form.ttlValue()));
        } catch (NumberFormatException invalid) {
            throw ValidationException.invalid("ttlValue", ValidationReason.NOT_AN_INTEGER, invalid);
        }
        sessions.updatePolicy(parsed, form.ttlUnit(), form.shown(), actor);
        return sessions.hasEnded(currentFamilyId);
    }

    public boolean revokeFamily(@Nullable String familyId, @Nullable String currentFamilyId, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(currentFamilyId, null)));
        sessions.revokeFamily(familyId, actor);
        return currentFamilyId != null && familyId != null && Objects.equals(currentFamilyId, VisibleText.token(familyId));
    }

    public void revokeAll(OwnerIdentity actor) {
        sessions.revokeAll(actor);
    }

    private Map<String, @Nullable Object> model(@Nullable String currentFamilyId, @Nullable PolicyForm form) {
        SessionsOverview overview = sessions.overview(currentFamilyId);
        PolicyForm display = defaultForm(overview.policy());
        PolicyForm resolvedForm = form != null ? form : display;
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("overview", overview);
        model.put("policy", overview.policy());
        model.put("activeSessions", overview.activeSessions());
        model.put("policyForm", resolvedForm);
        model.put("ttlDisplayValue", display.ttlValue());
        model.put("ttlDisplayUnitKey", "sessions.unit." + display.ttlUnit());
        model.put("minMinutes", AdminSessionService.MIN_TTL_MINUTES);
        model.put("maxMinutes", AdminSessionService.MAX_TTL_MINUTES);
        return model;
    }

    private static PolicyForm defaultForm(SessionPolicy policy) {
        int ttlMinutes = policy.ttlMinutes();
        AdminSessionTtlUnit unit = AdminSessionTtlUnit.displayUnitFor(ttlMinutes);
        return new PolicyForm(String.valueOf(ttlMinutes / unit.minutes()), unit.wireValue(), policy.shown());
    }
}
