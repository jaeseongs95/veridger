// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * What an owner operation did; the {@code operation} column of {@code owner_audit} holds the constant name (at most 20
 * characters, the length of the column).
 */
public enum OwnerAction {
    GRANT_ISSUED,
    GRANT_REVOKED,
    SESSION_ALIAS_SET,
    KEY_REGISTERED,
    KEY_REPLACED,
    KEY_REVOKED,
    HOST_KEY_REGISTERED,
    HOST_KEY_REVOKED,
    TOKEN_ISSUED,
    TOKEN_REVOKED,
    CODE_SET,
    PROJECT_ADDED,
    PROJECT_RENAMED,
    PROJECT_EDITED,
    MILESTONE_CLOSED,
    MILESTONE_ARCHIVED,
    MILESTONE_RESTORED,
    /** A milestone name that the name rule cannot address was replaced by the upgrade; the detail keeps the old name. */
    MILESTONE_RENAMED,
    DRIVER_REGISTERED,
    IMPORT,
    PASSKEY_CODE_ISSUED,
    PASSKEY_REGISTERED,
    PASSKEY_REVOKED,
    PASSKEY_RESET,
    ATTACHMENT_REKEY,
    ATTACHMENT_LOCATION,
    ATTACHMENT_LIMIT,
    ORPHANS_PURGED,
    SESSION_POLICY_SET,
    SESSION_REVOKED,
    SESSION_REVOKED_ALL,
    SESSION_COMPROMISE,
    OAUTH_CLIENT_ADDED,
    OAUTH_CLIENT_EDITED,
    OAUTH_CLIENT_REVOKED,
    OAUTH_GRANT_ISSUED,
    OAUTH_GRANT_REVOKED,
    /** The owner retired an OAuth signing key that no longer signed ({@code oauth-key-retire}); the subject is its key id. */
    OAUTH_KEY_RETIRED,
    /** The owner updated or reset the OAuth access/refresh token lifetime policy from the admin console. */
    OAUTH_TTL_SET,
    /**
     * The server revoked admin session families whose sign-in or credential is no longer the configured one (when it starts,
     * or when such a family is restored); the actor is {@code system}.
     */
    SIGN_IN_CHANGED,
    /**
     * The owner restored a 12.x link of a release criterion to another version into the read-only archive of such links; the
     * subject names the criterion and the version name, the detail the source. Releases before 18.2.0 wrote it.
     */
    CRIT_LINK_RESTORED,
    /**
     * The owner confirmed that a 12.x link of a release criterion to another version is given up; the
     * subject and detail are those of {@link #CRIT_LINK_RESTORED}. Releases before 18.2.0 wrote it.
     */
    CRIT_LINK_DISCARDED,
    /**
     * The owner added or changed the definition of a project attribute ({@code project_attr_def}); the subject is the attribute
     * name, the detail what changed. A change of the values of a project is {@link #PROJECT_EDITED}.
     */
    PROJECT_ATTR_DEF,
    /** The owner issued a project-scoped CI upload token; the subject is the token id and project. */
    CI_TOKEN_ISSUE,
    /** The owner revoked a CI upload token; the subject is the token id and project. */
    CI_TOKEN_REVOKE,
    /** The owner added, changed, paused, or revoked a CI OIDC trust policy; the subject is the policy id and project. */
    OIDC_TRUST_SET,
    /** The owner changed the runtime OAuth operational setting row; the subject is {@code oauth-setting}. */
    OAUTH_SETTING_SET,
    /** The owner requested a signing key rotation for the next MCP server startup; the subject is the rotation id. */
    OAUTH_KEY_ROTATE,
    /** The owner revoked all live OAuth token families at once; fits VARCHAR(20). */
    OAUTH_GRANT_REV_ALL,
    /** The owner pruned unused dynamically registered OAuth clients immediately. */
    OAUTH_DCR_PRUNED,
    /** The owner cleared pending OAuth consent requests. */
    OAUTH_CONSENT_CLEAR,
    /** The owner published a work rule set revision. */
    RULE_PUBLISH,
    /** The owner created, renamed, retired, edited drafts of, or reverted a work rule set. */
    RULE_SET_EDIT,
    /** The owner linked, unlinked, reordered, or toggled all-projects on a shared work rule set. */
    RULE_SET_LINK,
    /** The owner accepted or rejected a work rule proposal. */
    RULE_PROPOSAL_DECIDE,
    /** The owner completed an issue or task in a CHECK project while required rules were unchecked. */
    RULE_GATE_OVERRIDE,
    /** The owner created a reusable session permission preset. */
    GRANT_PRESET_ADD,
    /** The owner updated a reusable session permission preset. */
    GRANT_PRESET_EDIT,
    /** The owner deleted a reusable session permission preset. */
    GRANT_PRESET_DEL,
    /** The owner saved the guidelines that a reviewer reads before a verdict; the detail names the new version. */
    REVIEW_GUIDE_SET,
    /** The owner confirmed, refused or retired a purpose of a project; the detail names the action and the purpose. */
    PURPOSE_DECIDE
}
