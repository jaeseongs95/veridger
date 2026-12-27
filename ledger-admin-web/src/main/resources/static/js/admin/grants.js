// SPDX-License-Identifier: AGPL-3.0-or-later

// The grants page: the server pages, narrows and orders the sessions (a GET form, so the SPA navigation loads the page for
// the filters like any list) and draws the selected session beside the list. The browser puts the values of a session or a
// project grant into its dialog, splits a "<host>:<session id>" author into its fields, and keeps the permission summary of
// the filter. It also moves from the editor of a project to the confirmation of its revocation, and puts the keyboard focus
// where the page says.

import { appUrl, setField, setText } from "./dom.js";
import { closeModal, onModalOpen, openWith, setDialogTitle, triggerOf } from "./modal.js";
import { wasKept } from "./parts.js";
import { checkScopes, syncScopeSelection } from "./scopes.js";
import { expectName } from "./confirm.js";

// The session whose detail the owner left with "back to the list": its row link takes the focus on the list page.
let grantsReturnFocus;
// The server-rendered names of the projects of the grant dialog, kept while its options are narrowed to a session's.
let enrolledProjects = new Map();

function hostOptionsOf(selectEl) {
  if (!selectEl) { return []; }
  return Array.from(selectEl.options)
    .map((opt) => opt.value)
    .filter((v) => v && v !== "custom");
}

function defaultHostOf(selectEl) {
  const opts = hostOptionsOf(selectEl);
  return opts.length > 0 ? opts[0] : "custom";
}

function syncHostSelect(prefix) {
  const hostEl = document.getElementById(prefix + "-host");
  const customWrap = document.getElementById(prefix + "-custom-host-wrap");
  const customInput = document.getElementById(prefix + "-custom-host");
  if (!hostEl || !customWrap) { return; }
  const isCustom = hostEl.value === "custom";
  customWrap.hidden = !isCustom;
  if (customInput) {
    customInput.required = isCustom && !hostEl.disabled;
    if (!isCustom) { customInput.value = ""; }
  }
}

// Fills the host, custom host and session id fields of {@code prefix} from a full author; locked (a session card's action),
// only the hidden combined author field is sent.
function populateSplitAuthor(prefix, fullAuthor, locked) {
  const authorHidden = document.getElementById(prefix + "-author");
  const hostEl = document.getElementById(prefix + "-host");
  const customInput = document.getElementById(prefix + "-custom-host");
  const sessionInput = document.getElementById(prefix + "-session-id");
  if (authorHidden) { authorHidden.value = fullAuthor || ""; }
  if (!hostEl || !sessionInput) { return; }
  const knownHosts = new Set(hostOptionsOf(hostEl));
  const fallbackHost = defaultHostOf(hostEl);
  const isLocked = Boolean(locked);
  if (!fullAuthor) {
    hostEl.disabled = false;
    hostEl.value = fallbackHost;
    if (customInput) { customInput.value = ""; customInput.disabled = false; customInput.readOnly = false; }
    sessionInput.value = "";
    sessionInput.disabled = false;
    sessionInput.readOnly = false;
    sessionInput.required = true;
    syncHostSelect(prefix);
    return;
  }
  const colon = fullAuthor.indexOf(":");
  const hostPart = colon > 0 ? fullAuthor.slice(0, colon) : "";
  const sessionPart = colon > 0 ? fullAuthor.slice(colon + 1) : fullAuthor;
  if (knownHosts.has(hostPart)) {
    hostEl.value = hostPart;
    if (customInput) { customInput.value = ""; }
  } else if (hostPart) {
    hostEl.value = "custom";
    if (customInput) { customInput.value = hostPart; }
  } else {
    hostEl.value = fallbackHost;
    if (customInput) { customInput.value = ""; }
  }
  sessionInput.value = sessionPart;
  hostEl.disabled = isLocked;
  if (customInput) {
    customInput.disabled = isLocked;
    customInput.readOnly = isLocked;
  }
  sessionInput.disabled = isLocked;
  sessionInput.readOnly = isLocked;
  sessionInput.required = !isLocked;
  syncHostSelect(prefix);
}

onModalOpen("modal-session-alias", (trigger) => {
  setField("session-alias-author", trigger.dataset.author);
  setField("session-alias-name", trigger.dataset.alias);
  setField("session-alias-shown", trigger.dataset.shownAlias);
  setText("session-alias-author-label", trigger.dataset.authorLabel);
});

onModalOpen("modal-delete-session", (trigger) => {
  const label = trigger.dataset.authorLabel || trigger.dataset.author || "";
  setField("delete-session-author", trigger.dataset.author);
  setField("delete-session-number", trigger.dataset.sessionNo);
  setText("delete-session-author-label", label);
  setText("delete-session-expected-name", label);
  const title = document.getElementById("delete-session-title");
  if (title && title.dataset.titlePattern) { title.textContent = title.dataset.titlePattern.replace("{0}", label); }
  const count = document.getElementById("delete-session-count");
  if (count && count.dataset.pattern) { count.textContent = count.dataset.pattern.replace("{0}", trigger.dataset.grantCount || "0"); }
  expectName("delete-session-confirm", label);
});

// The scopes matrix of one project of a session.
onModalOpen("modal-edit-scopes", (trigger, dialog) => {
  const form = document.getElementById("edit-scopes-form");
  const author = trigger.dataset.author || "";
  const project = trigger.dataset.project || "";
  const scopesCsv = trigger.dataset.scopes || "";
  setField("edit-scopes-author", author);
  setField("edit-scopes-project", project);
  setField("edit-scopes-shown", trigger.dataset.grants || "");
  setText("edit-scopes-author-label", trigger.dataset.authorLabel || author);
  setText("edit-scopes-project-label", trigger.dataset.projectLabel || enrolledProjects.get(project) || project);
  dialog.dataset.authorLabel = trigger.dataset.authorLabel || author;
  dialog.dataset.projectLabel = trigger.dataset.projectLabel || project;
  dialog.dataset.scopeCount = trigger.dataset.scopeCount || "0";
  setField("edit-scopes-expires", trigger.dataset.expires || "");
  setField("edit-scopes-note", trigger.dataset.note || "");
  if (form) {
    form.dataset.initialScopes = scopesCsv;
    form.dataset.initialExpires = trigger.dataset.expires || "";
    form.dataset.initialNote = trigger.dataset.note || "";
    checkScopes(form, scopesCsv);
  }
});

// The dialog is for the session of {@code author}, which is then locked, or for one that the owner types.
function shapeGrantDialog(author) {
  const titleEl = document.getElementById("modal-add-project-title");
  if (titleEl) {
    titleEl.textContent = (author ? titleEl.dataset.titleSession : titleEl.dataset.titleManual) || titleEl.textContent;
  }
  populateSplitAuthor("enrolled", author, Boolean(author));
}

// The permissions of a project for a session (a session card's action) or a manual grant.
onModalOpen("modal-add-project", (trigger) => {
  const mode = trigger.dataset.grantMode || "manual";
  const form = document.getElementById("add-project-form");
  if (form) {
    form.reset();
    syncScopeSelection(form);
  }
  shapeGrantDialog(mode === "session" ? (trigger.dataset.author || "") : "");
  setField("enrolled-alias", trigger.dataset.alias || "");
  const shownAlias = document.getElementById("enrolled-shown-alias");
  if (shownAlias) { shownAlias.value = trigger.dataset.shownAlias || shownAlias.dataset.none; }
  const enrolledProjectSelect = document.getElementById("enrolled-project");
  if (enrolledProjectSelect) {
    const allowed = mode === "session" ? new Set((trigger.dataset.availableProjects || "").split(",")) : null;
    const options = Array.from(enrolledProjects)
      .filter(([id]) => !allowed || allowed.has(id))
      .map(([id, name]) => new Option(name, id));
    enrolledProjectSelect.replaceChildren(...options);
  }
});

// The revocation of all permissions of a session, or of one project of it.
onModalOpen("modal-confirm-revoke", (trigger) => {
  const target = trigger.dataset.revokeTarget === "project" ? "project" : "session";
  const label = trigger.dataset.authorLabel || trigger.dataset.author || "";
  const projectLabel = trigger.dataset.projectLabel || trigger.dataset.project || "";
  setField("revoke-author", trigger.dataset.author || "");
  setField("revoke-project", target === "project" ? (trigger.dataset.project || "") : "");
  setText("revoke-summary-author", label);
  const projLabel = document.getElementById("revoke-summary-project");
  if (projLabel) { projLabel.textContent = target === "project" ? projectLabel : (projLabel.dataset.allLabel || ""); }
  const count = document.getElementById("revoke-summary-count");
  if (count && count.dataset.pattern) { count.textContent = count.dataset.pattern.replace("{0}", trigger.dataset.grantCount || "0"); }
  const title = document.getElementById("modal-confirm-revoke-title");
  if (title) {
    const pattern = target === "project" ? title.dataset.titleProject : title.dataset.titleSession;
    if (pattern) { title.textContent = pattern.replace("{0}", label).replace("{1}", projectLabel); }
  }
  const impact = document.getElementById("modal-confirm-revoke-impact");
  if (impact) { impact.textContent = target === "project" ? impact.dataset.impactProject : impact.dataset.impactSession; }
  const submit = document.getElementById("revoke-submit");
  if (submit) { submit.textContent = target === "project" ? submit.dataset.labelProject : submit.dataset.labelSession; }
});

// Creating or editing a custom permission preset.
onModalOpen("modal-preset-editor", (trigger, dialog) => {
  const form = document.getElementById("preset-editor-form");
  const edit = trigger.dataset.presetMode === "edit";
  setDialogTitle("modal-preset-editor-title", edit);
  const submitEl = document.getElementById("preset-editor-submit");
  if (submitEl) {
    submitEl.textContent = edit ? (submitEl.dataset.labelEdit || submitEl.textContent)
      : (submitEl.dataset.labelAdd || submitEl.textContent);
  }
  if (form) {
    form.setAttribute("action", edit
      ? (form.dataset.actionEdit || appUrl("grants/presets/edit").pathname)
      : (form.dataset.actionAdd || appUrl("grants/presets").pathname));
  }
  setField("preset-editor-id", edit ? (trigger.dataset.presetId || "") : "");
  setField("preset-editor-version", edit ? (trigger.dataset.presetVersion || "") : "");
  setField("preset-editor-name", edit ? (trigger.dataset.presetName || "") : "");
  setField("preset-editor-description", edit ? (trigger.dataset.presetDescription || "") : "");
  setField("preset-editor-expiry", edit ? (trigger.dataset.presetExpiryDays || "") : "");
  if (form) { checkScopes(form, trigger.dataset.presetScopes); }
  delete dialog.dataset.dirty;
}, { afterParent: true });

onModalOpen("modal-delete-preset", (trigger, dialog) => {
  const name = trigger.dataset.presetName || "";
  setField("delete-preset-id", trigger.dataset.presetId || "");
  setField("delete-preset-version", trigger.dataset.presetVersion || "");
  setField("delete-preset-name", name);
  setText("delete-preset-name-label", name || "—");
  delete dialog.dataset.dirty;
}, { afterParent: true });

// The custom host field shows only for "custom"; a pasted "<host>:<session-id>" of a known host is split into its fields.
function connectAuthorFields(signal) {
  document.querySelectorAll("[data-host-select]").forEach((sel) => {
    const prefix = sel.dataset.hostSelect;
    sel.addEventListener("change", () => syncHostSelect(prefix), { signal });
    syncHostSelect(prefix);
  });
  document.querySelectorAll("[data-session-paste]").forEach((input) => {
    const prefix = input.dataset.sessionPaste;
    input.addEventListener("input", () => {
      if (input.readOnly || input.disabled) { return; }
      const raw = input.value.trim();
      const colon = raw.indexOf(":");
      if (colon <= 0 || colon === raw.length - 1) { return; }
      const hostEl = document.getElementById(prefix + "-host");
      if (!hostEl || hostEl.disabled) { return; }
      const hostPart = raw.slice(0, colon);
      if (new Set(hostOptionsOf(hostEl)).has(hostPart)) {
        hostEl.value = hostPart;
        input.value = raw.slice(colon + 1);
        syncHostSelect(prefix);
      }
    }, { signal });
  });
}

// The permission summary of the scope filter, and the focus: back on the session the owner came from, or where the page says.
function connectSessionToolbar(signal) {
  if (!document.querySelector("[data-session-toolbar]")) { return; }
  const scopeFilter = document.getElementById("grant-scope-filter");
  const scopeInputs = Array.from(scopeFilter.querySelectorAll('input[type="checkbox"]'));
  const scopeSummary = document.getElementById("grant-scope-selection");
  const showScopeSummary = () => {
    const chosen = scopeInputs.filter((input) => input.checked).length;
    scopeSummary.textContent = chosen === 0 ? scopeFilter.dataset.anyLabel
      : scopeFilter.dataset.countPattern.replace("{0}", String(chosen));
  };
  scopeFilter.addEventListener("change", showScopeSummary, { signal });
  showScopeSummary();

  const focusTarget = [...document.querySelectorAll("#main [data-grants-focus]")].find((element) => !wasKept(element));
  const pendingReturnAuthor = grantsReturnFocus;
  grantsReturnFocus = undefined;
  const tryRestoreSessionFocus = () => {
    if (!pendingReturnAuthor) { return false; }
    const backTo = Array.from(document.querySelectorAll("[data-session-link]"))
      .find((link) => link.dataset.author === pendingReturnAuthor);
    if (backTo) {
      backTo.focus();
      return true;
    }
    return false;
  };
  if (tryRestoreSessionFocus()) { return; }
  if (pendingReturnAuthor) {
    document.addEventListener("veridger:grids-ready", () => {
      if (!tryRestoreSessionFocus() && focusTarget && !document.querySelector("dialog[open]")) {
        focusTarget.focus({ preventScroll: true });
      }
    }, { once: true, signal });
  } else if (focusTarget && !document.querySelector("dialog[open]")) {
    focusTarget.focus({ preventScroll: true });
  }
}

// From the scopes editor of a project to the confirmation of the revocation of all its permissions.
function revokeFromEditor() {
  const editor = document.getElementById("modal-edit-scopes");
  const author = document.getElementById("edit-scopes-author").value;
  const project = document.getElementById("edit-scopes-project").value;
  const returnFocus = triggerOf(editor);
  closeModal(editor);
  // unsaved edits keep the editor open behind its own question: the revocation asks only once the editor is gone
  if (editor.open) { return; }
  openWith("modal-confirm-revoke", {
    revokeTarget: "project",
    author,
    project,
    authorLabel: editor.dataset.authorLabel || author,
    projectLabel: editor.dataset.projectLabel || project,
    grantCount: editor.dataset.scopeCount || "0"
  }, returnFocus);
}

/** Connects the author fields and the grant dialogs of the page (before the dialog triggers run). */
export function connectGrantForms(signal) {
  const enrolledProjectSelect = document.getElementById("enrolled-project");
  enrolledProjects = new Map(Array.from(enrolledProjectSelect?.options ?? [], (option) => [option.value, option.label]));
  connectAuthorFields(signal);
  // a refused form of a session comes back as the form of that session
  const grantForm = document.getElementById("add-project-form");
  const refusedSession = grantForm?.dataset.refusedSession;
  if (refusedSession && !wasKept(grantForm)) { shapeGrantDialog(refusedSession); }
}

/** Connects the session list of the grants page: its filter summary, its focus and the way back from a session. */
export function connectGrantSessions(signal) {
  connectSessionToolbar(signal);
  document.addEventListener("click", (event) => {
    const back = event.target.closest("[data-grants-back]");
    if (back) { grantsReturnFocus = back.dataset.author; return; }
    if (event.target.closest("[data-revoke-project-from-editor]")) { revokeFromEditor(); }
  }, { signal });
}
