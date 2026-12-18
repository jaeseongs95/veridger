"use strict";
// Non-security UI interactions for Ledger Admin Web (strict CSP: zero inline scripts or handlers).
// Handles: theme switcher, responsive sidebar drawer, clipboard copy with polite toast,
// unified native <dialog> modals (Projects, Grants, Codes), Korean IME-safe search & filters,
// grants tabs/scope matrix/expiry presets/key-block auto-fill, codes editor/state modals,
// and progressive JSON diff rendering in history.
let pageListeners;
// The SPA replaces the filter controls along with the rest of the page after a write.
const listFilterValues = new Map();
// The session whose detail the owner left with "back to the list": its row link takes the focus on the list page.
let grantsReturnFocus;

function initializeAdminPage() {
  pageListeners?.abort();
  pageListeners = new AbortController();
  const listen = (name, handler) => document.addEventListener(name, handler, { signal: pageListeners.signal });
  const toastRegion = document.getElementById("ui-toast");

  function promoteToastPopover(region) {
    if (!region || typeof region.showPopover !== "function") { return; }
    try {
      if (region.matches(":popover-open")) { region.hidePopover(); }
      region.showPopover();
    } catch (err) {
      if (!(err instanceof DOMException && (err.name === "NotSupportedError" || err.name === "InvalidStateError"))) {
        console.error("Failed to show toast popover", err);
      }
    }
  }

  function hideToastPopoverIfEmpty(region) {
    if (!region || region.children.length > 0 || typeof region.hidePopover !== "function") { return; }
    try {
      if (region.matches(":popover-open")) { region.hidePopover(); }
    } catch (err) {
      if (!(err instanceof DOMException && (err.name === "NotSupportedError" || err.name === "InvalidStateError"))) {
        console.error("Failed to hide toast popover", err);
      }
    }
  }

  function showToast(message) {
    if (!toastRegion || !message) { return; }
    const item = document.createElement("div");
    item.className = "toast";
    item.textContent = message;
    toastRegion.appendChild(item);
    promoteToastPopover(toastRegion);
    window.setTimeout(() => {
      item.remove();
      hideToastPopoverIfEmpty(toastRegion);
    }, 2800);
  }

  function formatCount(el, visible, total) {
    if (!el) { return; }
    const pattern = el.dataset.countPattern || "Showing {0} of {1}";
    el.textContent = pattern.replace("{0}", String(visible)).replace("{1}", String(total));
  }

  function setField(id, value) {
    const el = document.getElementById(id);
    if (!el || value === undefined) { return; }
    el.value = value;
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }

  // Project attributes: the edit form takes the stored values of the project from data-attrs (JSON: name -> values, and
  // "<name>.main" -> main code); an attribute without stored values shows its default.
  // The project attributes of a JSON text: its object, or undefined (logged) when the text is no JSON or no object.
  function attributesObject(attrsJson) {
    let parsed;
    try {
      parsed = JSON.parse(attrsJson);
    } catch (err) {
      if (err instanceof SyntaxError) {
        console.error("Failed to parse project attributes JSON", err);
        return undefined;
      }
      throw err;
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      console.error("Expected JSON object for project attributes");
      return undefined;
    }
    return parsed;
  }

  function fillProjectAttributes(dialog, attrsJson) {
    dialog.querySelector("[data-attrs-parse-error]")?.remove();
    const submitBtn = dialog.querySelector('button[type="submit"]');
    if (submitBtn && submitBtn.dataset.attrsLocked === "true") {
      submitBtn.disabled = false;
      delete submitBtn.dataset.attrsLocked;
    }
    let values = {};
    if (attrsJson) {
      const parsed = attributesObject(attrsJson);
      if (parsed === undefined) {
        const body = dialog.querySelector(".modal-body");
        if (body) {
          const alertEl = document.createElement("p");
          alertEl.className = "alert alert-danger";
          alertEl.setAttribute("role", "alert");
          alertEl.dataset.attrsParseError = "true";
          alertEl.textContent = document.getElementById("navigation-status")?.dataset.loadFailed
            || "Could not load project attributes.";
          body.prepend(alertEl);
        }
        if (submitBtn) {
          submitBtn.disabled = true;
          submitBtn.dataset.attrsLocked = "true";
        }
        return false;
      }
      values = parsed;
    }
    dialog.querySelectorAll("[data-attr-name]").forEach((field) => {
      const name = field.dataset.attrName;
      const fallback = field.dataset.attrDefault ? [field.dataset.attrDefault] : [];
      const list = Array.isArray(values[name]) ? values[name] : fallback;
      field.querySelectorAll("input[type=checkbox]").forEach((box) => { box.checked = list.includes(box.value); });
      field.querySelectorAll("select:not([data-attr-main]), input:not([type=checkbox]):not([type=hidden])").forEach((input) => {
        if (input.tagName === "SELECT" && input.hasAttribute("data-attr-flag")) {
          input.value = list.includes("Y") ? "Y" : "N";
        } else {
          input.value = list.length > 0 ? list[0] : "";
        }
      });
      const main = field.querySelector("[data-attr-main]");
      if (main) { main.value = values[name + ".main"] || ""; }
    });
    syncProjectAttributes(dialog);
    return true;
  }

  // An attribute shown only while a flag is on (data-show-when) is hidden while that flag is off.
  function syncProjectAttributes(root) {
    root.querySelectorAll("[data-project-attributes]").forEach((set) => {
      set.querySelectorAll("[data-show-when]").forEach((field) => {
        const flag = set.querySelector("[data-attr-name='" + field.dataset.showWhen + "'] [data-attr-flag]");
        field.hidden = flag ? flag.value !== "Y" : false;
      });
      syncRulesEnforceInfo(set);
    });
  }

  function syncRulesEnforceInfo(set) {
    const field = set.querySelector("[data-attr-name='rules_enforce']");
    if (!field) { return; }
    const select = field.querySelector("select");
    const info = field.querySelector("[data-rules-enforce-info]");
    if (!select || !info) { return; }
    const dialog = set.closest("dialog");
    const verifyRequired = !dialog || dialog.dataset.verifyRequired !== "false";
    const unacked = (dialog && dialog.dataset.unackedCount) || "0";
    const checkOption = select.querySelector("option[value='CHECK']");
    if (checkOption) {
      checkOption.disabled = !verifyRequired;
      if (!verifyRequired && select.value === "CHECK") { select.value = "NONE"; }
    }
    const guard = info.querySelector("[data-rules-check-guard]");
    if (guard) { guard.hidden = verifyRequired; }
    const summary = info.querySelector("[data-rules-enforce-summary]");
    if (summary && info.dataset.msgPattern) {
      summary.textContent = info.dataset.msgPattern
        .replace("{0}", info.dataset.minHook || "17.0.0")
        .replace("{1}", unacked);
    }
    info.hidden = select.value !== "ACK" && select.value !== "CHECK" && verifyRequired;
  }

  listen("change", (event) => {
    const target = event.target;
    if (!(target instanceof Element)) { return; }
    const set = target.closest("[data-project-attributes]");
    if (!set) { return; }
    // A kind whose code suggests test cases turns them on when it is checked (the owner can still turn them off).
    if (target.matches("input[type=checkbox][data-suggest-tests='true']") && target.checked) {
      const flag = set.querySelector("[data-attr-name='test_cases'] [data-attr-flag]");
      if (flag && flag.value !== "Y") { flag.value = "Y"; }
    }
    syncProjectAttributes(set.parentElement || set);
  });

  syncProjectAttributes(document);

  function setText(id, value) {
    const el = document.getElementById(id);
    if (!el || value === undefined) { return; }
    el.textContent = value;
  }

  // 3. History back button (error page)
  document.querySelectorAll("[data-go-back]").forEach((btn) => {
    btn.addEventListener("click", () => {
      if (window.history.length > 1) { window.history.back(); }
      else { window.location.href = btn.dataset.fallback || "/"; }
    });
  });

  // 4. One-click clipboard copy ([data-copy] or [data-copy-target])
  listen("click", (event) => {
    const btn = event.target.closest("[data-copy], [data-copy-target]");
    if (!btn) { return; }
    let text = btn.dataset.copy;
    if (text === undefined && btn.dataset.copyTarget) {
      const target = document.getElementById(btn.dataset.copyTarget);
      text = target ? target.textContent.trim() : "";
    }
    if (!text) { return; }
    const copiedMsg = btn.dataset.copied || (toastRegion ? toastRegion.dataset.copied : "Copied");
    const failedMsg = btn.dataset.copyFailed || (toastRegion ? toastRegion.dataset.copyFailed : "Copy failed");
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(
        () => showToast(copiedMsg),
        () => showToast(failedMsg)
      );
    } else {
      showToast(failedMsg);
    }
  });

  // 5. Unified Native <dialog> Modal System (scroll lock, IME guard, dirty-close protection)
  const dialogTriggerMap = new WeakMap();
  let imeComposing = false;
  listen("compositionstart", () => { imeComposing = true; });
  listen("compositionend", () => { imeComposing = false; });

  // Prevent accidental form submission while composing Korean/CJK IME input
  listen("keydown", (event) => {
    if (event.key === "Enter" && (imeComposing || event.isComposing || event.keyCode === 229)) {
      if (event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement) {
        event.preventDefault();
      }
    }
  });

  function syncModalScrollLock() {
    const sidebar = document.getElementById("sidebar");
    const drawerOpen = Boolean(sidebar && sidebar.dataset.open === "true");
    const modalOpen = Boolean(document.querySelector("dialog.modal-dialog[open]"));
    document.documentElement.classList.toggle("has-scroll-lock", drawerOpen || modalOpen);
  }

  function clearModalStatus(dialog) {
    const modalStatus = dialog.querySelector("[data-modal-status]");
    if (modalStatus) {
      modalStatus.hidden = true;
      modalStatus.textContent = "";
    }
    dialog.querySelector(".modal-dirty-confirm")?.remove();
  }

  function hasDirtyGuard(dialog) {
    return dialog.dataset.dirty === "true"
      && !dialog.hasAttribute("data-filter-sheet")
      && !dialog.querySelector("form[data-confirm-form]");
  }

  function promptDirtyClose(dialog) {
    const body = dialog.querySelector(".modal-body");
    if (!body) { closeModal(dialog, { force: true }); return; }
    let banner = dialog.querySelector(".modal-dirty-confirm");
    if (!banner) {
      banner = document.createElement("div");
      banner.className = "alert alert-warning modal-dirty-confirm";
      banner.setAttribute("role", "alert");

      const text = document.createElement("p");
      text.textContent = toastRegion?.dataset.dirtyMessage || "You have unsaved changes. Discard them and close?";
      banner.appendChild(text);

      const actions = document.createElement("div");
      actions.className = "modal-dirty-actions";

      const discardBtn = document.createElement("button");
      discardBtn.type = "button";
      discardBtn.className = "danger btn-sm";
      discardBtn.textContent = toastRegion?.dataset.dirtyDiscard || "Discard and close";
      discardBtn.addEventListener("click", () => closeModal(dialog, { force: true }));

      const keepBtn = document.createElement("button");
      keepBtn.type = "button";
      keepBtn.className = "secondary btn-sm";
      keepBtn.textContent = toastRegion?.dataset.dirtyKeep || "Keep editing";
      keepBtn.addEventListener("click", () => {
        banner.remove();
        dialog.querySelector('.modal-body input:not([type="hidden"]):not([disabled]), .modal-body textarea:not([disabled]), .modal-body select:not([disabled])')?.focus();
      });

      actions.append(discardBtn, keepBtn);
      banner.appendChild(actions);
      body.prepend(banner);
    }
    banner.querySelector("button")?.focus();
  }

  function openModal(dialog, triggerEl) {
    if (!dialog) { return; }
    clearModalStatus(dialog);
    delete dialog.dataset.dirty;
    dialogTriggerMap.set(dialog, triggerEl || null);
    if (!dialog.open) {
      if (typeof dialog.showModal === "function") {
        dialog.showModal();
      } else {
        dialog.setAttribute("open", "");
      }
    }
    syncModalScrollLock();
    // a form that came back with marked inputs puts the cursor on the first one that is wrong
    const focusable = dialog.querySelector('[aria-invalid="true"]') || dialog.querySelector("[data-initial-focus]")
      || dialog.querySelector(
      '.modal-body input:not([type="hidden"]):not([disabled]):not([readonly]), .modal-body textarea:not([disabled]), .modal-body select:not([disabled]), .modal-footer button[type="submit"]'
    );
    if (focusable) { focusable.focus(); }
  }

  function isModalLocked(dialog) {
    return Boolean(dialog && (dialog.dataset.modalLocked === "true"
      || dialog.querySelector('form[data-submitting="true"]')));
  }

  function isFocusableElement(el) {
    if (!el || typeof el.focus !== "function" || !document.contains(el)) { return false; }
    if (el.disabled || el.hidden || el.getAttribute("aria-hidden") === "true") { return false; }
    if (el.closest("[hidden]")) { return false; }
    const closedDetails = el.closest("details:not([open])");
    if (closedDetails && el.closest("summary") !== closedDetails.querySelector(":scope > summary")) {
      return false;
    }
    if (typeof el.checkVisibility === "function") {
      return el.checkVisibility({ visibilityProperty: true });
    }
    return el.getClientRects().length > 0;
  }

  function focusTrigger(dialog) {
    if (!dialogTriggerMap.has(dialog)) { return; }
    const trigger = dialogTriggerMap.get(dialog);
    dialogTriggerMap.delete(dialog);
    if (trigger && isFocusableElement(trigger)) {
      trigger.focus();
      return;
    }
    if (!trigger && dialog && dialog.id) {
      const opener = document.querySelector('[data-modal-open="' + CSS.escape(dialog.id) + '"]');
      if (opener && isFocusableElement(opener)) {
        opener.focus();
        return;
      }
    }
    const fallback = document.querySelector("#main h1, #main h2, #main");
    if (fallback) {
      if (!fallback.hasAttribute("tabindex")) { fallback.setAttribute("tabindex", "-1"); }
      fallback.focus();
    }
  }

  // The focus goes back to the trigger in the same task as the close: the close event comes later (Chromium fires it with
  // the next rendering frame), and until then the browser leaves the focus on whatever had it before the dialog opened.
  function closeModal(dialog, { force = false } = {}) {
    if (!dialog || !dialog.open || isModalLocked(dialog)) { return; }
    if (!force && hasDirtyGuard(dialog)) {
      promptDirtyClose(dialog);
      return;
    }
    clearModalStatus(dialog);
    delete dialog.dataset.dirty;
    if (dialog.id === "modal-test-case-edit") {
      const editForm = dialog.querySelector("form");
      if (editForm) { editForm.reset(); }
    }
    if (typeof dialog.close === "function") {
      dialog.close();
    } else {
      dialog.removeAttribute("open");
    }
    syncModalScrollLock();
    focusTrigger(dialog);
  }

  function bindDialogBehavior(dialog) {
    if (dialog.dataset.modalBound === "true") { return; }
    dialog.dataset.modalBound = "true";
    dialog.addEventListener("input", (event) => {
      if (dialog.open && event.target instanceof Element && event.target.closest("form")) {
        dialog.dataset.dirty = "true";
      }
    });
    dialog.addEventListener("change", (event) => {
      if (dialog.open && event.target instanceof Element && event.target.closest("form")) {
        dialog.dataset.dirty = "true";
      }
    });
    dialog.addEventListener("submit", () => {
      delete dialog.dataset.dirty;
    });
    // Restore focus to trigger when the browser closes the dialog by itself (Escape, a form of method dialog)
    dialog.addEventListener("close", () => {
      clearModalStatus(dialog);
      delete dialog.dataset.dirty;
      syncModalScrollLock();
      focusTrigger(dialog);
    });
    // Protect Korean IME composition, submitting dialogs, and unsaved form edits from closing dialog on Escape
    dialog.addEventListener("cancel", (event) => {
      if (imeComposing || isModalLocked(dialog)) {
        event.preventDefault();
        return;
      }
      if (hasDirtyGuard(dialog)) {
        event.preventDefault();
        promptDirtyClose(dialog);
      }
    });
    // Backdrop click closes dialog (only when clicking directly outside content box and not locked)
    dialog.addEventListener("click", (event) => {
      if (event.target !== dialog || isModalLocked(dialog)) { return; }
      const rect = dialog.getBoundingClientRect();
      const outside = event.clientX < rect.left || event.clientX > rect.right
        || event.clientY < rect.top || event.clientY > rect.bottom;
      if (outside) { closeModal(dialog); }
    });
  }

  document.querySelectorAll("dialog.modal-dialog").forEach(bindDialogBehavior);

  // Close buttons inside modals (footer cancel buttons close immediately; header X respects dirty guard)
  listen("click", (event) => {
    const closeEl = event.target.closest("[data-modal-close]");
    if (!closeEl) { return; }
    const dialog = closeEl.closest("dialog");
    if (dialog) {
      const explicitCancel = !closeEl.classList.contains("modal-close");
      closeModal(dialog, { force: explicitCancel });
    }
  });

  // 6. Expiry UTC quick presets & preset default expiry day buttons
  listen("click", (event) => {
    const daysBtn = event.target.closest("[data-preset-days-target]");
    if (daysBtn) {
      const input = document.getElementById(daysBtn.dataset.presetDaysTarget);
      if (input) {
        input.value = daysBtn.dataset.presetDays || "";
        input.dispatchEvent(new Event("change", { bubbles: true }));
        input.focus();
      }
      return;
    }
    const btn = event.target.closest("[data-expiry-target]");
    if (!btn) { return; }
    const input = document.getElementById(btn.dataset.expiryTarget);
    if (!input) { return; }
    const days = Number(btn.dataset.expiryDays);
    if (!Number.isFinite(days) || days <= 0) {
      input.value = "";
    } else {
      const targetDate = new Date(Date.now() + days * 24 * 60 * 60 * 1000);
      input.value = targetDate.toISOString().replace(/\.\d{3}Z$/, "Z");
    }
    input.dispatchEvent(new Event("change", { bubbles: true }));
    input.focus();
  });

  // 7. Scope Matrix (dirty tracking + presets + undo)
  function syncMatrix(form) {
    if (!form) { return; }
    const initialList = (form.dataset.initialScopes || "").split(",").map((s) => s.trim()).filter(Boolean);
    const initialSet = new Set(initialList);
    const chips = Array.from(form.querySelectorAll("[data-scope-chip]"));
    let added = 0;
    let removed = 0;

    chips.forEach((chip) => {
      const box = chip.querySelector('input[type="checkbox"]');
      if (!box) { return; }
      const token = box.value;
      const wasChecked = initialSet.has(token);
      const isChecked = box.checked;
      chip.classList.toggle("is-checked", isChecked);
      chip.classList.toggle("is-adding", !wasChecked && isChecked);
      chip.classList.toggle("is-removing", wasChecked && !isChecked);
      if (!wasChecked && isChecked) { added += 1; }
      if (wasChecked && !isChecked) { removed += 1; }
    });

    const statusEl = form.querySelector("[data-matrix-status]");
    const submitBtn = form.querySelector("[data-matrix-submit]");
    const resetBtn = form.querySelector("[data-scope-reset]");
    const dirty = added > 0 || removed > 0;

    if (statusEl) {
      statusEl.classList.toggle("is-dirty", dirty);
      statusEl.classList.toggle("muted", !dirty);
      if (!dirty) {
        statusEl.textContent = form.dataset.msgUnchanged || "No changes";
      } else {
        const parts = [];
        if (added > 0) { parts.push((form.dataset.msgAdded || "+{0}").replace("{0}", String(added))); }
        if (removed > 0) { parts.push((form.dataset.msgRemoved || "-{0}").replace("{0}", String(removed))); }
        statusEl.textContent = (form.dataset.msgChanged || "{0}").replace("{0}", parts.join(" · "));
      }
    }
    if (submitBtn) {
      submitBtn.classList.toggle("secondary", !dirty);
    }
    if (resetBtn) {
      resetBtn.hidden = !dirty;
    }
  }

  function scopeGroupMembers(form, group) {
    return Array.from(form.querySelectorAll(`input[name="scopes"][value^="${group.dataset.scopeGroup}_"]`));
  }

  const STANDARD_EXCLUDED_SCOPES = new Set(["verify", "test_review", "rule_publish", "rule_propose"]);

  function scopeTokenOf(box) {
    if (box.name === "projectScopes") {
      const sep = box.value.lastIndexOf(":");
      return sep >= 0 ? box.value.slice(sep + 1) : box.value;
    }
    return box.value;
  }

  function syncOAuthProjectChosen(group) {
    if (!group) { return; }
    const boxes = group.querySelectorAll('input[name="projectScopes"]');
    const chosen = group.querySelectorAll('input[name="projectScopes"]:checked').length;
    formatCount(group.querySelector("[data-oauth-chosen]"), chosen, boxes.length);
  }

  function syncSensitiveRuleWarnings(container) {
    const hasPublish = Boolean(
      container.querySelector('input[type="checkbox"][name="scopes"][value="rule_publish"]:checked')
      || container.querySelector('input[type="checkbox"][name="projectScopes"][value$=":rule_publish"]:checked')
    );
    const hasPropose = Boolean(
      container.querySelector('input[type="checkbox"][name="scopes"][value="rule_propose"]:checked')
      || container.querySelector('input[type="checkbox"][name="projectScopes"][value$=":rule_propose"]:checked')
    );
    container.querySelectorAll("[data-rule-publish-warning]").forEach((el) => { el.hidden = !hasPublish; });
    container.querySelectorAll("[data-rule-propose-warning]").forEach((el) => { el.hidden = !hasPropose; });
  }

  function syncScopeSelection(form) {
    form.querySelectorAll("[data-scope-group]").forEach((group) => {
      const members = scopeGroupMembers(form, group);
      const allChecked = members.every((member) => member.checked);
      group.checked = allChecked;
      group.indeterminate = !allChecked && members.some((member) => member.checked);
    });
    const warningRoot = form.closest("form") || form;
    syncSensitiveRuleWarnings(warningRoot);
    if (form.classList.contains("oauth-project-scopes")) { syncOAuthProjectChosen(form); }
    if (form.hasAttribute("data-scope-matrix")) { syncMatrix(form); }
  }

  document.querySelectorAll("[data-scope-matrix], [data-scope-picker]").forEach((form) => {
    syncScopeSelection(form);
    form.addEventListener("change", (event) => {
      const changed = event.target;
      if (changed.hasAttribute("data-scope-group")) {
        scopeGroupMembers(form, changed).forEach((box) => { box.checked = changed.checked; });
      }
      if (changed.name === "scopes" || changed.hasAttribute("data-scope-group")) {
        syncScopeSelection(form);
      }
    });
  });

  listen("click", (event) => {
    const presetBtn = event.target.closest("[data-scope-preset]");
    if (presetBtn) {
      const container = presetBtn.closest("[data-scope-matrix], [data-scope-picker], .oauth-project-scopes");
      if (!container) { return; }
      const preset = presetBtn.dataset.scopePreset;
      const boxes = container.querySelectorAll(
        'input[type="checkbox"][name="scopes"], input[type="checkbox"][name="projectScopes"]'
      );
      boxes.forEach((box) => {
        const token = scopeTokenOf(box);
        if (preset === "all") { box.checked = true; }
        else if (preset === "standard") { box.checked = !STANDARD_EXCLUDED_SCOPES.has(token); }
        else if (preset === "readonly") { box.checked = token === "read"; }
        else if (preset === "none") { box.checked = false; }
      });
      syncScopeSelection(container);
      const dlg = container.closest("dialog.modal-dialog");
      if (dlg && dlg.open) { dlg.dataset.dirty = "true"; }
      return;
    }

    const customPresetBtn = event.target.closest("[data-custom-preset-scopes]");
    if (customPresetBtn) {
      const container = customPresetBtn.closest("[data-scope-matrix], [data-scope-picker], .oauth-project-scopes");
      if (!container) { return; }
      const tokenSet = new Set((customPresetBtn.dataset.customPresetScopes || "")
        .split(",").map((s) => s.trim()).filter(Boolean));
      const boxes = container.querySelectorAll(
        'input[type="checkbox"][name="scopes"], input[type="checkbox"][name="projectScopes"]'
      );
      boxes.forEach((box) => {
        box.checked = tokenSet.has(scopeTokenOf(box));
      });
      const expiryTargetId = customPresetBtn.dataset.customPresetExpiryTarget;
      const expiryDaysRaw = customPresetBtn.dataset.customPresetExpiryDays;
      if (expiryTargetId && expiryDaysRaw) {
        const days = Number(expiryDaysRaw);
        const expiryInput = document.getElementById(expiryTargetId);
        if (expiryInput && Number.isFinite(days) && days > 0) {
          const targetDate = new Date(Date.now() + days * 24 * 60 * 60 * 1000);
          expiryInput.value = targetDate.toISOString().replace(/\.\d{3}Z$/, "Z");
        }
      }
      syncScopeSelection(container);
      const dlg = container.closest("dialog.modal-dialog");
      if (dlg && dlg.open) { dlg.dataset.dirty = "true"; }
      const presetName = customPresetBtn.dataset.customPresetName || "";
      if (presetName && toastRegion && toastRegion.dataset.presetApplied) {
        showToast(toastRegion.dataset.presetApplied.replace("{0}", presetName));
      }
      return;
    }

    const saveAsPresetBtn = event.target.closest("[data-save-as-preset]");
    if (saveAsPresetBtn) {
      const sourceFormId = saveAsPresetBtn.dataset.saveAsPreset;
      const sourceForm = sourceFormId ? document.getElementById(sourceFormId) : saveAsPresetBtn.closest("form");
      const editorDialog = document.getElementById("modal-preset-editor");
      if (!sourceForm || !editorDialog) { return; }
      const checkedTokens = Array.from(sourceForm.querySelectorAll('input[type="checkbox"][name="scopes"]:checked'))
        .map((box) => box.value);
      // Keep the parent grant modal open in the top-layer stack so unsaved form edits are never discarded.
      const synth = document.createElement("button");
      synth.hidden = true;
      synth.dataset.modalOpen = "modal-preset-editor";
      synth.dataset.presetMode = "add";
      synth.dataset.presetScopes = checkedTokens.join(",");
      synth.dataset.keepParent = "true";
      document.getElementById("main").appendChild(synth);
      synth.click();
      synth.remove();
      dialogTriggerMap.set(editorDialog, saveAsPresetBtn);
      return;
    }

    const undoBtn = event.target.closest("[data-scope-reset]");
    if (undoBtn) {
      const form = undoBtn.closest("[data-scope-matrix]");
      if (!form) { return; }
      const initialSet = new Set((form.dataset.initialScopes || "").split(",").map((s) => s.trim()).filter(Boolean));
      form.querySelectorAll('input[type="checkbox"][name="scopes"]').forEach((box) => {
        box.checked = initialSet.has(box.value);
      });
      syncScopeSelection(form);
    }
  });

  // 8. Common Codes editor conditional state (direction for RELATION_KIND, operational attribute impact, reactivation)
  const codeGroupSelect = document.getElementById("group");
  const codeDirectionWrap = document.getElementById("direction-field");
  const codeDirectionSelect = document.getElementById("direction");
  const codeStateSelect = document.getElementById("state");
  const codeReactivationWrap = document.getElementById("reactivation-field");
  const codeImpactWrap = document.getElementById("impact-confirm-field");
  const codeImpactSummary = document.getElementById("impact-confirm-summary");
  const codeImpactBox = document.getElementById("confirmImpact");
  const codeAffectedNotice = document.getElementById("code-affected-notice");
  const codeEditorForm = document.getElementById("code-editor-form");

  function parseJsonObjectStrict(raw) {
    if (!raw) { return { ok: true, value: {} }; }
    try {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        return { ok: true, value: parsed };
      }
      return { ok: false, error: new SyntaxError("Expected JSON object") };
    } catch (err) {
      if (err instanceof SyntaxError) {
        console.error("Failed to parse JSON object attribute", err);
        return { ok: false, error: err };
      }
      throw err;
    }
  }

  function setCodeEditorCorrupt(corrupt) {
    if (!codeEditorForm) { return; }
    const dialog = codeEditorForm.closest("dialog");
    const status = dialog ? dialog.querySelector("[data-modal-status]") : null;
    const submitBtn = codeEditorForm.querySelector('button[type="submit"]');
    if (submitBtn) { submitBtn.disabled = corrupt; }
    if (status) {
      if (corrupt) {
        status.textContent = codeEditorForm.dataset.corruptError || "Corrupted attribute metadata; reload the page before saving.";
        status.hidden = false;
      } else {
        status.hidden = true;
        status.textContent = "";
      }
    }
  }

  function syncCodeSlotLabels() {
    if (!codeGroupSelect) { return; }
    document.querySelectorAll("[data-code-slot]").forEach((slot) => {
      let named = false;
      slot.querySelectorAll("[data-slot-label]").forEach((label) => {
        const mine = label.dataset.group === codeGroupSelect.value;
        label.hidden = !mine;
        named = named || mine;
      });
      const plain = slot.querySelector("[data-slot-default]");
      if (plain) { plain.hidden = named; }
    });
  }

  function fillCodeAttributes(json) {
    const parsed = parseJsonObjectStrict(json);
    if (!parsed.ok) {
      setCodeEditorCorrupt(true);
      return;
    }
    setCodeEditorCorrupt(false);
    const values = parsed.value;
    document.querySelectorAll("[data-code-slot] input[data-slot-column]").forEach((input) => {
      const value = values[input.dataset.slotColumn];
      input.value = typeof value === "string" ? value : "";
    });
  }

  function syncCodeFormState() {
    syncCodeSlotLabels();
    if (codeGroupSelect && codeDirectionWrap) {
      const isRelation = codeGroupSelect.value === "RELATION_KIND";
      codeDirectionWrap.classList.toggle("form-field-muted", !isRelation);
      if (!isRelation && codeDirectionSelect) {
        codeDirectionSelect.value = "";
      }
    }
    if (codeStateSelect && codeReactivationWrap && codeEditorForm) {
      const wasInactive = codeEditorForm.dataset.originalState === "INACTIVE";
      const reactivating = wasInactive && codeStateSelect.value === "ACTIVE";
      codeReactivationWrap.classList.toggle("alert-warning", reactivating);
      codeReactivationWrap.hidden = !wasInactive;
    }
    if (codeEditorForm && codeGroupSelect) {
      const opSlotsParsed = parseJsonObjectStrict(codeEditorForm.dataset.operationalSlots);
      const origAttrsParsed = parseJsonObjectStrict(codeEditorForm.dataset.originalAttrs);
      if (!opSlotsParsed.ok || !origAttrsParsed.ok) {
        setCodeEditorCorrupt(true);
        return;
      }
      setCodeEditorCorrupt(false);
      const opSlotsByGroup = opSlotsParsed.value;
      const opSlots = Array.isArray(opSlotsByGroup[codeGroupSelect.value]) ? opSlotsByGroup[codeGroupSelect.value] : [];
      const isEdit = codeEditorForm.dataset.codeAction === "edit";
      const affected = codeEditorForm.dataset.affectedProjects || "0";
      if (codeAffectedNotice) {
        const showNotice = isEdit && opSlots.length > 0;
        codeAffectedNotice.hidden = !showNotice;
        if (showNotice && codeAffectedNotice.dataset.noticePattern) {
          codeAffectedNotice.textContent = codeAffectedNotice.dataset.noticePattern.replace("{0}", affected);
        }
      }
      if (codeImpactWrap && codeImpactBox) {
        const origAttrs = origAttrsParsed.value;
        let opChanged = false;
        if (isEdit && opSlots.length > 0) {
          opSlots.forEach((col) => {
            const input = codeEditorForm.querySelector(`input[data-slot-column="${col}"]`);
            if (!input) { return; }
            const orig = typeof origAttrs[col] === "string" ? origAttrs[col].trim() : "";
            const curr = (input.value || "").trim();
            if (curr !== orig) {
              opChanged = true;
            }
          });
        }
        const hasServerError = Boolean(document.getElementById("confirm-impact-error"));
        const showImpact = opChanged || hasServerError;
        codeImpactWrap.hidden = !showImpact;
        codeImpactBox.required = showImpact;
        if (!showImpact) { codeImpactBox.checked = false; }
        if (showImpact && codeImpactSummary && codeImpactSummary.dataset.summaryPattern) {
          codeImpactSummary.textContent = codeImpactSummary.dataset.summaryPattern.replace("{0}", affected);
        }
      }
    }
  }
  if (codeGroupSelect) {
    codeGroupSelect.addEventListener("change", syncCodeFormState);
    if (codeStateSelect) { codeStateSelect.addEventListener("change", syncCodeFormState); }
    if (codeEditorForm) {
      codeEditorForm.querySelectorAll("[data-code-slot] input[data-slot-column]").forEach((input) => {
        input.addEventListener("input", syncCodeFormState);
        input.addEventListener("change", syncCodeFormState);
      });
    }
    syncCodeFormState();
  }

  // Keep the server-rendered names when filtering the grant dialog's project options.
  const enrolledProjectSelect = document.getElementById("enrolled-project");
  const enrolledProjects = new Map(Array.from(enrolledProjectSelect?.options ?? [],
    (option) => [option.value, option.label]));

  // Typed-name confirmation of a dangerous action: the confirm button stays disabled until the text typed is the name
  // shown, compared once a Korean IME composition has ended; Enter while composing never sends the form.
  function syncConfirmName(form) {
    const input = form.querySelector("[data-confirm-name]");
    const submit = form.querySelector("[data-confirm-submit]");
    if (!input || !submit) { return; }
    const matches = input.value.trim() !== "" && input.value.trim() === (input.dataset.expected || "").trim();
    submit.disabled = !matches;
  }
  document.querySelectorAll("form[data-confirm-form]").forEach((form) => {
    const input = form.querySelector("[data-confirm-name]");
    let composing = false;
    input.addEventListener("compositionstart", () => { composing = true; });
    input.addEventListener("compositionend", () => { composing = false; syncConfirmName(form); });
    input.addEventListener("input", () => { if (!composing) { syncConfirmName(form); } });
    input.addEventListener("keydown", (event) => {
      if (event.key === "Enter" && (composing || event.isComposing || event.keyCode === 229)) { event.preventDefault(); }
    });
    form.addEventListener("submit", (event) => {
      syncConfirmName(form);
      if (composing || form.querySelector("[data-confirm-submit]").disabled) { event.preventDefault(); }
    });
    syncConfirmName(form);
  });

  // Split host + session ID helpers (Grants add/revoke modals)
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
    // When locked (session-card action), disable all split fields so only the hidden combined author field submits.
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

  document.querySelectorAll("[data-host-select]").forEach((sel) => {
    const prefix = sel.dataset.hostSelect;
    sel.addEventListener("change", () => syncHostSelect(prefix));
    syncHostSelect(prefix);
  });

  // Auto-split when user pastes "<host>:<session-id>" into the Session ID input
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
      const sessionPart = raw.slice(colon + 1);
      const knownHosts = new Set(hostOptionsOf(hostEl));
      if (knownHosts.has(hostPart)) {
        hostEl.value = hostPart;
        input.value = sessionPart;
        syncHostSelect(prefix);
      }
    });
  });

  // 9. Unified Modal Open Triggers & Context Population (Projects, Grants, Common Codes)
  listen("click", (event) => {
    const trigger = event.target.closest("[data-modal-open]");
    if (!trigger) { return; }
    const modalId = trigger.dataset.modalOpen;
    const dialog = modalId ? document.getElementById(modalId) : null;
    if (!dialog) { return; }

    // Clear prior 4xx server/SPA validation errors and aria-invalid state when reopening a shared <dialog>
    dialog.querySelectorAll(".alert-danger:not([data-modal-status]):not([data-project-edit-error]), .field-error, [data-spa-write-error]")
      .forEach((el) => el.remove());
    dialog.querySelectorAll("[aria-invalid]").forEach((el) => el.removeAttribute("aria-invalid"));
    dialog.querySelectorAll("[aria-describedby]").forEach((el) => {
      const remaining = (el.getAttribute("aria-describedby") || "")
        .split(/\s+/)
        .filter((id) => id && !id.endsWith("-error"));
      if (remaining.length > 0) {
        el.setAttribute("aria-describedby", remaining.join(" "));
      } else {
        el.removeAttribute("aria-describedby");
      }
    });
    const modalStatusEl = dialog.querySelector("[data-modal-status]");
    if (modalStatusEl) {
      modalStatusEl.textContent = "";
      modalStatusEl.hidden = true;
    }

    // Reset plain add form when requested
    if (trigger.dataset.modalReset === "true") {
      const form = dialog.querySelector("form");
      if (form) { form.reset(); }
    }

    if (modalId === "modal-project-edit") {
      setField("edit-project", trigger.dataset.project);
      setField("edit-project-version", trigger.dataset.version);
      setField("edit-project-name", trigger.dataset.name);
      setField("edit-project-description", trigger.dataset.description);
      setField("edit-project-active", trigger.dataset.active || "true");
      dialog.dataset.verifyRequired = trigger.dataset.verifyRequired || "true";
      dialog.dataset.unackedCount = trigger.dataset.unackedCount || "0";
      fillProjectAttributes(dialog, trigger.dataset.attrs);
      const error = dialog.querySelector("[data-project-edit-error]");
      if (error) { error.hidden = true; }
    }

    if (modalId === "modal-session-alias") {
      setField("session-alias-author", trigger.dataset.author);
      setField("session-alias-name", trigger.dataset.alias);
      setText("session-alias-author-label", trigger.dataset.authorLabel);
    }

    if (modalId === "modal-delete-session") {
      const label = trigger.dataset.authorLabel || trigger.dataset.author || "";
      setField("delete-session-author", trigger.dataset.author);
      setField("delete-session-number", trigger.dataset.sessionNo);
      setText("delete-session-author-label", label);
      setText("delete-session-expected-name", label);
      const title = document.getElementById("delete-session-title");
      if (title && title.dataset.titlePattern) { title.textContent = title.dataset.titlePattern.replace("{0}", label); }
      const count = document.getElementById("delete-session-count");
      if (count && count.dataset.pattern) { count.textContent = count.dataset.pattern.replace("{0}", trigger.dataset.grantCount || "0"); }
      const confirmInput = document.getElementById("delete-session-confirm");
      if (confirmInput) {
        confirmInput.value = "";
        confirmInput.dataset.expected = label;
        confirmInput.removeAttribute("aria-invalid");
        syncConfirmName(confirmInput.form);
      }
    }

    // Grants: Edit project scopes matrix modal
    if (modalId === "modal-edit-scopes") {
      const form = document.getElementById("edit-scopes-form");
      const author = trigger.dataset.author || "";
      const project = trigger.dataset.project || "";
      const scopesCsv = trigger.dataset.scopes || "";
      const scopeSet = new Set(scopesCsv.split(",").map((s) => s.trim()).filter(Boolean));
      setField("edit-scopes-author", author);
      setField("edit-scopes-project", project);
      setText("edit-scopes-author-label", trigger.dataset.authorLabel || author);
      setText("edit-scopes-project-label", trigger.dataset.projectLabel || enrolledProjects.get(project) || project);
      dialog.dataset.authorLabel = trigger.dataset.authorLabel || author;
      dialog.dataset.projectLabel = trigger.dataset.projectLabel || project;
      dialog.dataset.scopeCount = trigger.dataset.scopeCount || "0";
      setField("edit-scopes-expires", trigger.dataset.expires || "");
      setField("edit-scopes-note", trigger.dataset.note || "");
      if (form) {
        form.dataset.initialScopes = scopesCsv;
        form.querySelectorAll('input[type="checkbox"][name="scopes"]').forEach((box) => {
          box.checked = scopeSet.has(box.value);
        });
        syncScopeSelection(form);
      }
    }

    // Grants: Add project permissions / Manual grant modal
    if (modalId === "modal-add-project") {
      const mode = trigger.dataset.grantMode || "manual";
      const titleEl = document.getElementById("modal-add-project-title");
      const form = document.getElementById("add-project-form");
      if (titleEl) {
        titleEl.textContent = mode === "session"
          ? (titleEl.dataset.titleSession || titleEl.textContent)
          : (titleEl.dataset.titleManual || titleEl.textContent);
      }
      if (form) {
        form.reset();
        syncScopeSelection(form);
      }
      if (mode === "session") {
        populateSplitAuthor("enrolled", trigger.dataset.author || "", true);
      } else {
        populateSplitAuthor("enrolled", "", false);
      }
      setField("enrolled-alias", trigger.dataset.alias || "");
      if (enrolledProjectSelect) {
        const allowed = mode === "session" ? new Set((trigger.dataset.availableProjects || "").split(",")) : null;
        const options = Array.from(enrolledProjects)
          .filter(([id]) => !allowed || allowed.has(id))
          .map(([id, name]) => new Option(name, id));
        enrolledProjectSelect.replaceChildren(...options);
      }
    }

    // Grants: confirm the revocation of all permissions of the session, or of one project of it
    if (modalId === "modal-confirm-revoke") {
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
    }

    // OAuth: edit a manual client's name and redirect URIs, or confirm revocation of a client or connection
    if (modalId === "modal-edit-client") {
      const editClientId = trigger.dataset.editClientId || "";
      setField("edit-client-id", editClientId);
      setText("edit-client-id-label", editClientId);
      const nameInput = document.getElementById("edit-client-name");
      if (nameInput) {
        nameInput.value = trigger.dataset.clientName || "";
        nameInput.removeAttribute("aria-invalid");
      }
      const redirectsInput = document.getElementById("edit-redirect-uris");
      if (redirectsInput) {
        redirectsInput.value = trigger.dataset.redirectUris || "";
        redirectsInput.removeAttribute("aria-invalid");
      }
    }

    if (modalId === "modal-revoke-client") {
      const name = trigger.dataset.clientName || "";
      setField("revoke-client-id", trigger.dataset.clientId || "");
      setText("revoke-client-id-label", trigger.dataset.clientId || "");
      setText("revoke-client-expected-name", name);
      const title = document.getElementById("revoke-client-title");
      if (title && title.dataset.titlePattern) { title.textContent = title.dataset.titlePattern.replace("{0}", name); }
      const impact = document.getElementById("revoke-client-impact");
      if (impact && impact.dataset.pattern) { impact.textContent = impact.dataset.pattern.replace("{0}", trigger.dataset.liveConnections || "0"); }
      const confirmInput = document.getElementById("revoke-client-confirm");
      if (confirmInput) {
        confirmInput.value = "";
        confirmInput.dataset.expected = name;
        confirmInput.removeAttribute("aria-invalid");
        syncConfirmName(confirmInput.form);
      }
    }

    if (modalId === "modal-revoke-family") {
      setField("revoke-family-id", trigger.dataset.familyId || "");
      setText("revoke-family-id-label", trigger.dataset.familyId || "");
      setText("revoke-family-session", trigger.dataset.sessionLabel || "");
      setText("revoke-family-client", trigger.dataset.clientName || "");
    }

    if (modalId === "modal-retire-key") {
      const keyId = trigger.dataset.keyId || "";
      setField("retire-key-id", keyId);
      setText("retire-key-id-label", keyId);
      setText("retire-key-expected-name", keyId);
      const confirmInput = document.getElementById("retire-key-confirm");
      if (confirmInput) {
        confirmInput.value = "";
        confirmInput.dataset.expected = keyId;
        confirmInput.removeAttribute("aria-invalid");
        syncConfirmName(confirmInput.form);
      }
    }

    // Codes: Add / Edit modal
    if (modalId === "modal-code-editor") {
      const action = trigger.dataset.codeAction || "add";
      const titleEl = document.getElementById("modal-code-editor-title");
      const confirmBox = document.getElementById("confirmReactivation");
      if (titleEl) {
        titleEl.textContent = action === "edit"
          ? (titleEl.dataset.titleEdit || titleEl.textContent)
          : (titleEl.dataset.titleAdd || titleEl.textContent);
      }
      if (action === "add") {
        if (codeEditorForm) {
          codeEditorForm.reset();
          codeEditorForm.dataset.originalState = "ACTIVE";
          codeEditorForm.dataset.codeAction = "add";
          codeEditorForm.dataset.originalAttrs = "{}";
          codeEditorForm.dataset.affectedProjects = "0";
        }
        setField("state", "ACTIVE");
        setField("direction", "");
        fillCodeAttributes("");
        if (confirmBox) { confirmBox.checked = false; }
        if (codeImpactBox) { codeImpactBox.checked = false; }
      } else {
        setField("group", trigger.dataset.group || "");
        setField("code", trigger.dataset.code || "");
        setField("nameKo", trigger.dataset.nameKo || "");
        setField("nameEn", trigger.dataset.nameEn || "");
        setField("descriptionKo", trigger.dataset.descriptionKo || "");
        setField("descriptionEn", trigger.dataset.descriptionEn || "");
        setField("sortOrder", trigger.dataset.sortOrder || "");
        setField("state", trigger.dataset.state || "ACTIVE");
        setField("direction", trigger.dataset.direction || "");
        fillCodeAttributes(trigger.dataset.attrs || "");
        if (codeEditorForm) {
          codeEditorForm.dataset.originalState = trigger.dataset.state || "ACTIVE";
          codeEditorForm.dataset.codeAction = "edit";
          codeEditorForm.dataset.originalAttrs = trigger.dataset.attrs || "{}";
          codeEditorForm.dataset.affectedProjects = trigger.dataset.affectedProjects || "0";
        }
        if (confirmBox) { confirmBox.checked = false; }
        if (codeImpactBox) { codeImpactBox.checked = false; }
      }
      syncCodeFormState();
    }

    // Project attributes: Add / Edit modal; a system attribute keeps its name, format and code group
    if (modalId === "modal-attr-def") {
      const action = trigger.dataset.attrDefAction || "add";
      const form = document.getElementById("attr-def-form");
      const titleEl = document.getElementById("modal-attr-def-title");
      if (titleEl) {
        titleEl.textContent = action === "edit"
          ? (titleEl.dataset.titleEdit || titleEl.textContent)
          : (titleEl.dataset.titleAdd || titleEl.textContent);
      }
      const d = trigger.dataset;
      const editing = action === "edit";
      if (!editing && form) { form.reset(); }
      setField("attr-def-version", editing ? (d.version || "") : "");
      setField("attr-def-name", editing ? (d.name || "") : "");
      setField("attr-def-nameKo", editing ? (d.nameKo || "") : "");
      setField("attr-def-nameEn", editing ? (d.nameEn || "") : "");
      setField("attr-def-type", editing ? (d.type || "TEXT") : "TEXT");
      setField("attr-def-codeGroup", editing ? (d.codeGroup || "") : "");
      setField("attr-def-multi", editing ? (d.multi || "false") : "false");
      setField("attr-def-main", editing ? (d.main || "false") : "false");
      setField("attr-def-required", editing ? (d.required || "false") : "false");
      setField("attr-def-maxCount", editing ? (d.maxCount || "") : "");
      setField("attr-def-defaultValue", editing ? (d.defaultValue || "") : "");
      setField("attr-def-showWhen", editing ? (d.showWhen || "") : "");
      setField("attr-def-sortOrder", editing ? (d.sortOrder || "") : "");
      setField("attr-def-state", editing ? (d.state || "ACTIVE") : "ACTIVE");
      const fixed = editing && d.system === "true";
      ["attr-def-type", "attr-def-codeGroup"].forEach((id) => {
        const el = document.getElementById(id);
        if (el) { el.toggleAttribute("data-locked", fixed); el.setAttribute("aria-disabled", fixed ? "true" : "false"); }
      });
      const nameInput = document.getElementById("attr-def-name");
      if (nameInput) { nameInput.readOnly = editing; }
    }

    // Codes: Deactivate / Reactivate quick confirmation modal
    if (modalId === "modal-code-state") {
      const action = trigger.dataset.codeStateAction || "deactivate";
      const isDeactivate = action === "deactivate";
      const titleEl = document.getElementById("modal-code-state-title");
      const descEl = document.getElementById("modal-code-state-desc");
      const submitEl = document.getElementById("code-state-submit");
      const summaryBox = document.getElementById("code-state-summary");
      const reactivateWrap = document.getElementById("code-state-reactivate-wrap");
      const reactivateCheck = document.getElementById("code-state-confirm-reactivation");

      dialog.classList.toggle("modal-dialog-danger", isDeactivate);
      if (summaryBox) { summaryBox.classList.toggle("is-danger", isDeactivate); }
      if (titleEl) {
        titleEl.textContent = isDeactivate
          ? (titleEl.dataset.titleDeactivate || titleEl.textContent)
          : (titleEl.dataset.titleReactivate || titleEl.textContent);
      }
      if (descEl) {
        descEl.textContent = isDeactivate
          ? (descEl.dataset.descDeactivate || descEl.textContent)
          : (descEl.dataset.descReactivate || descEl.textContent);
      }
      if (submitEl) {
        submitEl.textContent = isDeactivate
          ? (submitEl.dataset.labelDeactivate || submitEl.textContent)
          : (submitEl.dataset.labelReactivate || submitEl.textContent);
        submitEl.classList.toggle("danger", isDeactivate);
      }
      setField("code-state-group", trigger.dataset.group || "");
      setField("code-state-code", trigger.dataset.code || "");
      setField("code-state-nameKo", trigger.dataset.nameKo || "");
      setField("code-state-nameEn", trigger.dataset.nameEn || "");
      setField("code-state-descriptionKo", trigger.dataset.descriptionKo || "");
      setField("code-state-descriptionEn", trigger.dataset.descriptionEn || "");
      setField("code-state-sortOrder", trigger.dataset.sortOrder || "");
      setField("code-state-direction", trigger.dataset.direction || "");
      setField("code-state-target", isDeactivate ? "INACTIVE" : "ACTIVE");

      setText("code-state-summary-group", trigger.dataset.groupLabel || trigger.dataset.group || "—");
      setText("code-state-summary-code", trigger.dataset.code || "—");
      setText("code-state-summary-name", trigger.dataset.displayName || trigger.dataset.nameKo || "—");

      if (reactivateWrap) { reactivateWrap.hidden = isDeactivate; }
      if (reactivateCheck) {
        reactivateCheck.checked = false;
        reactivateCheck.required = !isDeactivate;
      }
    }

    const parentDialog = trigger.closest("dialog.modal-dialog");
    let effectiveTrigger = trigger;
    const keepParent = trigger.dataset.keepParent === "true";
    if (!keepParent && parentDialog && parentDialog !== dialog && parentDialog.open) {
      effectiveTrigger = dialogTriggerMap.get(parentDialog) || trigger;
      closeModal(parentDialog, { force: true });
    }

    // Grants: Create / Edit custom permission preset modal
    if (modalId === "modal-preset-editor") {
      const form = document.getElementById("preset-editor-form");
      const mode = trigger.dataset.presetMode === "edit" ? "edit" : "add";
      const titleEl = document.getElementById("modal-preset-editor-title");
      const submitEl = document.getElementById("preset-editor-submit");
      if (titleEl) {
        titleEl.textContent = mode === "edit"
          ? (titleEl.dataset.titleEdit || titleEl.textContent)
          : (titleEl.dataset.titleAdd || titleEl.textContent);
      }
      if (submitEl) {
        submitEl.textContent = mode === "edit"
          ? (submitEl.dataset.labelEdit || submitEl.textContent)
          : (submitEl.dataset.labelAdd || submitEl.textContent);
      }
      if (form) {
        form.setAttribute("action", mode === "edit"
          ? (form.dataset.actionEdit || "/grants/presets/edit")
          : (form.dataset.actionAdd || "/grants/presets"));
      }
      setField("preset-editor-id", mode === "edit" ? (trigger.dataset.presetId || "") : "");
      setField("preset-editor-version", mode === "edit" ? (trigger.dataset.presetVersion || "") : "");
      setField("preset-editor-name", mode === "edit" ? (trigger.dataset.presetName || "") : "");
      setField("preset-editor-description", mode === "edit" ? (trigger.dataset.presetDescription || "") : "");
      setField("preset-editor-expiry", mode === "edit" ? (trigger.dataset.presetExpiryDays || "") : "");
      const scopeSet = new Set((trigger.dataset.presetScopes || "")
        .split(",").map((s) => s.trim()).filter(Boolean));
      if (form) {
        form.querySelectorAll('input[type="checkbox"][name="scopes"]').forEach((box) => {
          box.checked = scopeSet.has(box.value);
        });
        syncScopeSelection(form);
      }
      delete dialog.dataset.dirty;
    }

    // Grants: Delete custom permission preset modal
    if (modalId === "modal-delete-preset") {
      const name = trigger.dataset.presetName || "";
      setField("delete-preset-id", trigger.dataset.presetId || "");
      setField("delete-preset-version", trigger.dataset.presetVersion || "");
      setField("delete-preset-name", name);
      setText("delete-preset-name-label", name || "—");
      delete dialog.dataset.dirty;
    }

    openModal(dialog, effectiveTrigger);
  });

  // Auto-open any modal flagged with data-open-on-load="true" (e.g., 4xx recovery or fingerprint preview)
  const autoOpenModals = document.querySelectorAll('dialog.modal-dialog[data-open-on-load="true"]');
  autoOpenModals.forEach((dialog) => {
    openModal(dialog, null);
  });
  if (autoOpenModals.length === 0) {
    const firstInvalid = document.querySelector('main [aria-invalid="true"]');
    if (firstInvalid && typeof firstInvalid.focus === "function" && !firstInvalid.closest("dialog")) {
      firstInvalid.focus({ preventScroll: false });
    }
  }

  // 10. Generic Table Search (Projects) & Active Filter Switch — Korean IME-safe
  document.querySelectorAll("[data-table-search]").forEach((input) => {
    const targetId = input.dataset.tableSearch;
    const hasGrid = Boolean(targetId && window.VeridgerGrid && window.VeridgerGrid.hasGrid(targetId));
    const tbody = targetId ? document.getElementById(targetId) : null;
    if (!hasGrid && !tbody) { return; }
    const rows = tbody ? Array.from(tbody.querySelectorAll("[data-search-item]")) : [];
    const wrap = document.querySelector('[data-table-wrap="' + targetId + '"]');
    const countEl = document.querySelector('[data-search-count="' + targetId + '"]');
    const emptyEl = document.getElementById(targetId + "-empty");
    const resetBtn = document.querySelector('[data-search-reset="' + targetId + '"]');
    const activeFilter = document.querySelector('[data-project-active-filter="' + targetId + '"]');
    let composing = false;

    function applyTableSearch() {
      listFilterValues.set(input.id, input.value);
      if (activeFilter && activeFilter.id) {
        listFilterValues.set(activeFilter.id, String(activeFilter.checked));
      }
      const q = input.value.trim().toLowerCase();
      const activeOnly = activeFilter ? activeFilter.checked : false;
      let visible = 0;
      let total = rows.length;
      if (hasGrid) {
        const res = window.VeridgerGrid.applyFilter(targetId, (meta) => {
          const text = meta.searchText || "";
          const isActive = meta.projectActive !== "false";
          return (!activeOnly || isActive) && (!q || text.includes(q));
        });
        if (res) {
          visible = res.visible;
          total = res.total;
        }
      } else {
        rows.forEach((row) => {
          const text = (row.dataset.searchText || row.textContent || "").toLowerCase();
          const isActive = row.dataset.projectActive !== "false";
          const show = (!activeOnly || isActive) && (!q || text.includes(q));
          row.hidden = !show;
          if (show) { visible += 1; }
        });
      }
      formatCount(countEl, visible, total);
      if (wrap) {
        const wasHidden = wrap.hidden;
        wrap.hidden = visible === 0 && total > 0;
        if (hasGrid && wasHidden && !wrap.hidden) {
          window.VeridgerGrid.redrawTarget(targetId);
        }
      }
      if (emptyEl) { emptyEl.hidden = visible > 0 || total === 0; }
    }

    input.value = listFilterValues.get(input.id) ?? input.value;
    if (activeFilter && activeFilter.id && listFilterValues.has(activeFilter.id)) {
      activeFilter.checked = listFilterValues.get(activeFilter.id) === "true";
    }
    applyTableSearch();
    input.addEventListener("compositionstart", () => { composing = true; });
    input.addEventListener("compositionend", () => { composing = false; applyTableSearch(); });
    input.addEventListener("input", () => { if (!composing) { applyTableSearch(); } });
    if (activeFilter) {
      activeFilter.addEventListener("change", applyTableSearch);
    }
    if (resetBtn) {
      resetBtn.addEventListener("click", () => {
        input.value = "";
        if (activeFilter) { activeFilter.checked = false; }
        applyTableSearch();
        input.focus();
      });
    }
  });

  // 11. Grants: the server pages, narrows and orders the sessions (a GET form, so the SPA shell loads the page for the
  // filters like any list) and draws the selected session beside the list. The browser keeps the permission summary of
  // the dropdown, moves from the editor of a project to the confirmation of its
  // revocation, and puts the keyboard focus where the page says it belongs.
  const sessionToolbar = document.querySelector("[data-session-toolbar]");
  if (sessionToolbar) {
    const scopeFilter = document.getElementById("grant-scope-filter");
    const scopeInputs = Array.from(scopeFilter.querySelectorAll('input[type="checkbox"]'));
    const scopeSummary = document.getElementById("grant-scope-selection");

    function showScopeSummary() {
      const chosen = scopeInputs.filter((input) => input.checked).length;
      scopeSummary.textContent = chosen === 0 ? scopeFilter.dataset.anyLabel
        : scopeFilter.dataset.countPattern.replace("{0}", String(chosen));
    }

    scopeFilter.addEventListener("change", showScopeSummary);
    showScopeSummary();

    const focusTarget = document.querySelector("#main [data-grants-focus]");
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
    if (!tryRestoreSessionFocus()) {
      if (pendingReturnAuthor) {
        document.addEventListener("veridger:grids-ready", () => {
          if (!tryRestoreSessionFocus() && focusTarget && !document.querySelector("dialog[open]")) {
            focusTarget.focus({ preventScroll: true });
          }
        }, { once: true, signal: pageListeners.signal });
      } else if (focusTarget && !document.querySelector("dialog[open]")) {
        focusTarget.focus({ preventScroll: true });
      }
    }
  }

  listen("click", (event) => {
    const back = event.target.closest("[data-grants-back]");
    if (back) { grantsReturnFocus = back.dataset.author; return; }
    const fromEditor = event.target.closest("[data-revoke-project-from-editor]");
    if (!fromEditor) { return; }
    const editor = document.getElementById("modal-edit-scopes");
    const confirmDialog = document.getElementById("modal-confirm-revoke");
    const trigger = document.createElement("button");
    trigger.dataset.modalOpen = "modal-confirm-revoke";
    trigger.dataset.revokeTarget = "project";
    trigger.dataset.author = document.getElementById("edit-scopes-author").value;
    trigger.dataset.project = document.getElementById("edit-scopes-project").value;
    trigger.dataset.authorLabel = editor.dataset.authorLabel || trigger.dataset.author;
    trigger.dataset.projectLabel = editor.dataset.projectLabel || trigger.dataset.project;
    trigger.dataset.grantCount = editor.dataset.scopeCount || "0";
    const returnFocus = dialogTriggerMap.get(editor);
    closeModal(editor);
    trigger.hidden = true;
    document.getElementById("main").appendChild(trigger);
    trigger.click();
    trigger.remove();
    if (returnFocus) { dialogTriggerMap.set(confirmDialog, returnFocus); }
  });

  // 12. Common Codes Search + Group + State Filter — Korean IME-safe
  const codeToolbar = document.querySelector("[data-code-toolbar]");
  if (codeToolbar) {
    const searchInput = document.getElementById("code-search");
    const groupButtons = Array.from(codeToolbar.querySelectorAll("[data-filter-group]"));
    const stateButtons = Array.from(codeToolbar.querySelectorAll("[data-filter-state]"));
    const rows = Array.from(document.querySelectorAll("tr[data-code-row]"));
    const tableWrap = document.getElementById("codes-table-wrap");
    const hasCodeGrid = Boolean(tableWrap && window.VeridgerGrid && window.VeridgerGrid.hasWrap(tableWrap));
    const emptyNotice = document.getElementById("code-filter-empty");
    const resetBtn = document.getElementById("code-filter-reset");
    const countEl = document.getElementById("code-filter-count");
    let activeGroup = "ALL";
    let activeState = "ALL";
    let composing = false;

    function applyCodeFilters() {
      const q = (searchInput ? searchInput.value : "").trim().toLowerCase();
      let visible = 0;
      let total = rows.length;
      if (hasCodeGrid) {
        const res = window.VeridgerGrid.applyWrapFilter(tableWrap, (meta) => {
          const text = meta.searchText || "";
          const matchesQuery = !q || text.includes(q);
          const matchesGroup = activeGroup === "ALL" || meta.codeGroup === activeGroup;
          const matchesState = activeState === "ALL" || meta.codeState === activeState;
          return matchesQuery && matchesGroup && matchesState;
        });
        if (res) {
          visible = res.visible;
          total = res.total;
        }
      } else {
        rows.forEach((row) => {
          const text = (row.dataset.searchText || row.textContent || "").toLowerCase();
          const matchesQuery = !q || text.includes(q);
          const matchesGroup = activeGroup === "ALL" || row.dataset.codeGroup === activeGroup;
          const matchesState = activeState === "ALL" || row.dataset.codeState === activeState;
          const show = matchesQuery && matchesGroup && matchesState;
          row.hidden = !show;
          if (show) { visible += 1; }
        });
      }
      formatCount(countEl, visible, total);
      if (tableWrap) {
        const wasHidden = tableWrap.hidden;
        tableWrap.hidden = visible === 0 && total > 0;
        if (hasCodeGrid && wasHidden && !tableWrap.hidden) {
          window.VeridgerGrid.redrawWrap(tableWrap);
        }
      }
      if (emptyNotice) { emptyNotice.hidden = visible > 0 || total === 0; }
    }

    if (searchInput) {
      searchInput.addEventListener("compositionstart", () => { composing = true; });
      searchInput.addEventListener("compositionend", () => { composing = false; applyCodeFilters(); });
      searchInput.addEventListener("input", () => { if (!composing) { applyCodeFilters(); } });
    }
    groupButtons.forEach((btn) => {
      btn.addEventListener("click", () => {
        activeGroup = btn.dataset.filterGroup || "ALL";
        groupButtons.forEach((b) => b.setAttribute("aria-pressed", b === btn ? "true" : "false"));
        applyCodeFilters();
      });
    });
    stateButtons.forEach((btn) => {
      btn.addEventListener("click", () => {
        activeState = btn.dataset.filterState || "ALL";
        stateButtons.forEach((b) => b.setAttribute("aria-pressed", b === btn ? "true" : "false"));
        applyCodeFilters();
      });
    });
    if (resetBtn) {
      resetBtn.addEventListener("click", () => {
        if (searchInput) { searchInput.value = ""; }
        activeGroup = "ALL";
        activeState = "ALL";
        groupButtons.forEach((b) => b.setAttribute("aria-pressed", b.dataset.filterGroup === "ALL" ? "true" : "false"));
        stateButtons.forEach((b) => b.setAttribute("aria-pressed", b.dataset.filterState === "ALL" ? "true" : "false"));
        applyCodeFilters();
        if (searchInput) { searchInput.focus(); }
      });
    }
  }

  const attachmentDialog = document.getElementById("modal-history-attachment");
  if (attachmentDialog) {
    const body = attachmentDialog.querySelector("[data-attachment-body]");
    const title = attachmentDialog.querySelector("h2");
    const signal = pageListeners.signal;
    let pendingTrigger;
    const showMessage = (message, role) => {
      const status = document.createElement("p");
      status.setAttribute("role", role);
      status.textContent = message;
      body.replaceChildren(status);
    };
    // The view of an attachment that the server answers with; a failed request or an answer without the view is an error.
    const attachmentView = async (url) => {
      const response = await fetch(url, { signal, redirect: "error" });
      if (!response.ok) { throw new Error("Attachment request failed"); }
      const content = new DOMParser().parseFromString(await response.text(), "text/html")
        .querySelector("[data-attachment-content]");
      if (!content) { throw new Error("Attachment view missing"); }
      return content;
    };
    listen("click", async (event) => {
      const trigger = event.target.closest("[data-attachment-url]");
      if (!trigger || pendingTrigger === trigger) { return; }
      pendingTrigger = trigger;
      const details = trigger.hasAttribute("data-attachment-details");
      title.textContent = details ? attachmentDialog.dataset.detailTitle : attachmentDialog.dataset.downloadTitle;
      if (details) {
        showMessage(attachmentDialog.dataset.loading, "status");
        openModal(attachmentDialog, trigger);
      }
      trigger.setAttribute("aria-busy", "true");
      try {
        const content = await attachmentView(trigger.dataset.attachmentUrl);
        if (signal.aborted || pendingTrigger !== trigger || (details && !attachmentDialog.open)) { return; }
        const files = content.querySelectorAll("[data-attachment-file]");
        const download = files.length === 1 ? files[0].querySelector("a[download]") : null;
        if (!details && download) {
          body.replaceChildren(download);
          download.click();
          body.replaceChildren();
          return;
        }
        body.replaceChildren(content);
        content.dispatchEvent(new Event("veridger:attachment", { bubbles: true }));
        if (!details) { openModal(attachmentDialog, trigger); }
      } catch (err) {
        if (signal.aborted || pendingTrigger !== trigger || (details && !attachmentDialog.open)) { return; }
        console.error("Failed to load attachment details", err);
        showMessage(attachmentDialog.dataset.error, "alert");
        if (!details) { openModal(attachmentDialog, trigger); }
      } finally {
        if (pendingTrigger === trigger) { pendingTrigger = null; }
        trigger.removeAttribute("aria-busy");
      }
    });
  }

  // 13. History JSON diff progressive enhancement + modal JSON viewer
  const historyJsonDialog = document.getElementById("modal-history-json");
  const historyJsonPre = document.getElementById("history-json-pre");
  const historyJsonMeta = document.getElementById("history-json-meta");
  const historyJsonCopy = document.getElementById("history-json-copy");

  function openHistoryJsonModal(trigger, formattedJson, rowMeta) {
    if (!historyJsonDialog || !historyJsonPre) { return; }
    historyJsonPre.textContent = formattedJson;
    if (historyJsonMeta) {
      historyJsonMeta.textContent = rowMeta || "";
      historyJsonMeta.hidden = !rowMeta;
    }
    if (historyJsonCopy) {
      historyJsonCopy.dataset.copy = formattedJson;
    }
    openModal(historyJsonDialog, trigger);
    const closeBtn = historyJsonDialog.querySelector("[data-modal-close]");
    if (closeBtn) { closeBtn.focus(); }
  }

  function enhanceHistoryChangeCells() {
    document.querySelectorAll("[data-changes-json]").forEach((cell) => {
      if (cell.dataset.changesReady === "true") { return; }
      cell.dataset.changesReady = "true";
      const raw = (cell.dataset.changesPayload !== undefined ? cell.dataset.changesPayload : cell.textContent).trim();
      delete cell.dataset.changesPayload;
      if (!raw || raw === "{}") {
        const noneLabel = cell.dataset.noneLabel || "—";
        cell.textContent = "";
        const muted = document.createElement("span");
        muted.className = "muted";
        muted.textContent = noneLabel;
        cell.appendChild(muted);
        return;
      }
      let parsed = null;
      try {
        parsed = JSON.parse(raw);
      } catch (err) {
        if (err instanceof SyntaxError) {
          console.warn("Skipping non-JSON history changes payload", err);
          return;
        }
        throw err;
      }
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) { return; }
      const keys = Object.keys(parsed);
      if (keys.length === 0) {
        const noneLabel = cell.dataset.noneLabel || "—";
        cell.textContent = "";
        const muted = document.createElement("span");
        muted.className = "muted";
        muted.textContent = noneLabel;
        cell.appendChild(muted);
        return;
      }

      const formatted = JSON.stringify(parsed, null, 2);
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "secondary btn-sm";
      btn.setAttribute("data-open-history-json", "");
      btn.textContent = cell.dataset.changeCount.replace("{0}", String(keys.length));
      const rowMeta = [cell.dataset.rowId, cell.dataset.rowTarget, cell.dataset.rowOp, cell.dataset.rowAuthor]
        .filter(Boolean).join(" · ");
      btn.addEventListener("click", () => {
        openHistoryJsonModal(btn, formatted, rowMeta);
      });
      cell.replaceChildren(btn);
    });
  }

  enhanceHistoryChangeCells();
  listen("veridger:grids-ready", enhanceHistoryChangeCells);

  // 13b. Verification targets overflow modal (primary target + '+N more' button)
  listen("click", (event) => {
    const targetsBtn = event.target instanceof Element
      ? event.target.closest("[data-open-verification-targets]")
      : null;
    if (!targetsBtn) { return; }
    const dialog = document.getElementById("modal-verification-targets");
    const list = document.getElementById("verification-targets-modal-list");
    const metaEl = document.getElementById("verification-targets-meta");
    const source = targetsBtn.closest(".verification-targets")?.querySelector(".verification-targets-full");
    if (!dialog || !list || !source) { return; }
    list.replaceChildren();
    source.querySelectorAll(":scope > li").forEach((item) => {
      list.appendChild(item.cloneNode(true));
    });
    if (metaEl) {
      const metaText = targetsBtn.dataset.targetsMeta || "";
      metaEl.textContent = metaText;
      metaEl.hidden = !metaText;
    }
    openModal(dialog, targetsBtn);
    const closeBtn = dialog.querySelector("[data-modal-close]");
    if (closeBtn) { closeBtn.focus(); }
  });

  // 13c. Project Quick Links top-layer modal (prevents table-wrap overflow clipping)
  listen("click", (event) => {
    const linksBtn = event.target instanceof Element
      ? event.target.closest("[data-open-project-links]")
      : null;
    if (!linksBtn) { return; }
    const dialog = document.getElementById("modal-project-links");
    const grid = document.getElementById("modal-project-links-grid");
    const metaEl = document.getElementById("modal-project-links-meta");
    const source = linksBtn.closest(".vg-cell-content, td")?.querySelector(".project-links-list");
    if (!dialog || !grid || !source) { return; }
    grid.replaceChildren();
    source.querySelectorAll(":scope > a").forEach((link) => {
      const cloned = link.cloneNode(true);
      cloned.addEventListener("click", () => closeModal(dialog, { force: true }));
      grid.appendChild(cloned);
    });
    if (metaEl) {
      const label = [linksBtn.dataset.projectTitle, linksBtn.dataset.projectId].filter(Boolean).join(" · ");
      metaEl.textContent = label;
      metaEl.hidden = !label;
    }
    openModal(dialog, linksBtn);
    const firstLink = grid.querySelector("a");
    if (firstLink) { firstLink.focus(); }
  });
  // 12. Milestone bulk selection & lifecycle confirmation modal (strict CSP, zero innerHTML)
  const msModal = document.getElementById("modal-milestone-lifecycle");
  const msBulkRoot = document.querySelector("[data-milestone-bulk-root]");

  function openMilestoneLifecycleModal(targetStatus, items, mode, triggerEl) {
    if (!msModal || !items || items.length === 0) { return; }
    const form = msModal.querySelector("#milestone-lifecycle-modal-form");
    const statusInput = msModal.querySelector("[data-ms-modal-status]");
    const forceInput = msModal.querySelector("[data-ms-modal-force]");
    const inputsBox = msModal.querySelector("[data-ms-modal-inputs]");
    const titleEl = msModal.querySelector("[data-ms-modal-title]");
    const subtitleEl = msModal.querySelector("[data-ms-modal-subtitle]");
    const submitBtn = msModal.querySelector("[data-ms-modal-submit]");
    const archiveWarn = msModal.querySelector("[data-ms-archive-warning]");
    const forceNotice = msModal.querySelector("[data-ms-force-notice]");
    if (!form || !statusInput || !forceInput || !inputsBox) { return; }

    const key = targetStatus.toLowerCase();
    const titleMap = {
      closed: msModal.dataset.titleClosed,
      archived: msModal.dataset.titleArchived,
      active: msModal.dataset.titleActive
    };
    const subtitleMap = {
      closed: msModal.dataset.subtitleClosed,
      archived: msModal.dataset.subtitleArchived,
      active: msModal.dataset.subtitleActive
    };
    const submitMap = {
      closed: msModal.dataset.submitClosed,
      archived: msModal.dataset.submitArchived,
      active: msModal.dataset.submitActive
    };

    if (titleEl && titleMap[key]) { titleEl.textContent = titleMap[key]; }
    if (subtitleEl && subtitleMap[key]) {
      subtitleEl.textContent = subtitleMap[key].replace("{0}", String(items.length));
    }
    if (submitBtn && submitMap[key]) { submitBtn.textContent = submitMap[key]; }

    const groups = { READY_TO_CLOSE: [], EMPTY: [], BLOCKED: [] };
    let hasNonReady = false;
    let hidesCriteria = false;
    items.forEach((item) => {
      const bucket = groups[item.state] ? item.state : "BLOCKED";
      groups[bucket].push(item);
      if (bucket !== "READY_TO_CLOSE") { hasNonReady = true; }
      if (item.hidesCriteria) { hidesCriteria = true; }
    });

    const groupLabels = {
      READY_TO_CLOSE: msModal.dataset.groupReady || "Ready ({0})",
      EMPTY: msModal.dataset.groupEmpty || "Empty ({0})",
      BLOCKED: msModal.dataset.groupBlocked || "Blocked ({0})"
    };
    ["READY_TO_CLOSE", "EMPTY", "BLOCKED"].forEach((state) => {
      const section = msModal.querySelector(`[data-ms-group="${state}"]`);
      if (!section) { return; }
      const list = section.querySelector("[data-ms-group-list]");
      const heading = section.querySelector("[data-ms-group-title]");
      const entries = groups[state];
      section.hidden = entries.length === 0;
      if (heading) { heading.textContent = groupLabels[state].replace("{0}", String(entries.length)); }
      if (list) {
        list.replaceChildren(...entries.map((entry) => {
          const li = document.createElement("li");
          li.textContent = entry.name;
          return li;
        }));
      }
    });

    const needsForce = targetStatus !== "ACTIVE" && hasNonReady;
    if (forceNotice) { forceNotice.hidden = !needsForce; }
    if (archiveWarn) { archiveWarn.hidden = !(targetStatus === "ARCHIVED" && hidesCriteria); }

    form.setAttribute("action", mode === "single" ? msModal.dataset.singleAction : msModal.dataset.bulkAction);
    statusInput.value = targetStatus;
    forceInput.value = needsForce ? "true" : "false";

    const fieldName = mode === "single" ? "milestoneId" : "milestoneIds";
    inputsBox.replaceChildren(...items.map((item) => {
      const hidden = document.createElement("input");
      hidden.type = "hidden";
      hidden.name = fieldName;
      hidden.value = item.id;
      return hidden;
    }));

    openModal(msModal, triggerEl);
  }

  if (msBulkRoot) {
    const maxBulk = Number(msBulkRoot.dataset.maxBulk) || 50;
    const countEl = msBulkRoot.querySelector("[data-milestone-selected-count]");
    const actionButtons = Array.from(msBulkRoot.querySelectorAll("[data-milestone-bulk-action]"));
    const checkboxes = () => Array.from(msBulkRoot.querySelectorAll("input.milestone-select-box"));

    function syncMilestoneSelection() {
      const selected = checkboxes().filter((box) => box.checked);
      if (countEl) {
        const pattern = msBulkRoot.dataset.selectedPattern || "{0} / {1} selected";
        countEl.textContent = pattern.replace("{0}", String(selected.length)).replace("{1}", String(maxBulk));
      }
      actionButtons.forEach((btn) => { btn.disabled = selected.length === 0; });
    }

    msBulkRoot.addEventListener("change", (event) => {
      const box = event.target;
      if (!box.matches("input.milestone-select-box")) { return; }
      if (box.checked) {
        const selected = checkboxes().filter((item) => item.checked);
        if (selected.length > maxBulk) {
          box.checked = false;
          const pattern = msBulkRoot.dataset.limitPattern || "Maximum {0} selected.";
          showToast(pattern.replace("{0}", String(maxBulk)));
        }
      }
      syncMilestoneSelection();
    });

    msBulkRoot.addEventListener("click", (event) => {
      const selectBtn = event.target.closest("[data-milestone-select]");
      if (selectBtn) {
        const mode = selectBtn.dataset.milestoneSelect;
        let count = 0;
        let capped = false;
        checkboxes().forEach((box) => {
          if (mode === "CLEAR") {
            box.checked = false;
            return;
          }
          const matches = box.dataset.readinessState === mode;
          if (matches && count < maxBulk) {
            box.checked = true;
            count += 1;
          } else {
            box.checked = false;
            if (matches) { capped = true; }
          }
        });
        if (capped) {
          const pattern = msBulkRoot.dataset.limitPattern || "Maximum {0} selected.";
          showToast(pattern.replace("{0}", String(maxBulk)));
        }
        syncMilestoneSelection();
        return;
      }

      const bulkBtn = event.target.closest("[data-milestone-bulk-action]");
      if (bulkBtn) {
        const selected = checkboxes().filter((box) => box.checked).map((box) => ({
          id: box.value,
          name: box.dataset.milestoneName || box.value,
          state: box.dataset.readinessState || "BLOCKED",
          hidesCriteria: box.dataset.hidesCriteria === "true"
        }));
        if (selected.length === 0) { return; }
        openMilestoneLifecycleModal(bulkBtn.dataset.milestoneBulkAction, selected, "bulk", bulkBtn);
      }
    });

    syncMilestoneSelection();
  }

  if (msModal) {
    document.addEventListener("submit", (event) => {
      const form = event.target;
      if (!form || !form.matches("form[data-milestone-single-form]")) { return; }
      const state = form.dataset.readinessState || "BLOCKED";
      const targetStatus = form.dataset.targetStatus || "CLOSED";
      if (targetStatus === "ACTIVE" || state === "READY_TO_CLOSE") { return; }
      event.preventDefault();
      openMilestoneLifecycleModal(targetStatus, [{
        id: form.dataset.milestoneId || "",
        name: form.dataset.milestoneName || "",
        state,
        hidesCriteria: form.dataset.hidesCriteria === "true"
      }], "single", event.submitter || form);
    }, { capture: true, signal: pageListeners.signal });
  }

  document.querySelectorAll("select[data-milestone-source]").forEach(initializeMilestoneFilter);

  document.querySelectorAll("select[data-project-reload]").forEach((select) => {
    const form = select.closest("form");
    const isFilterForm = Boolean(form && form.classList.contains("list-filters"));
    const draftKey = "veridger:draft:" + window.location.pathname;
    if (!isFilterForm && form) {
      try {
        const saved = window.sessionStorage.getItem(draftKey);
        if (saved) {
          window.sessionStorage.removeItem(draftKey);
          const draft = JSON.parse(saved);
          if (draft && typeof draft === "object") {
            Object.entries(draft).forEach(([name, value]) => {
              if (name === "project" || name === "operationKey" || name === "_csrf" || name === "milestoneIds") { return; }
              const field = form.elements.namedItem(name);
              if (field && typeof value === "string" && "value" in field && !field.value) {
                field.value = value;
              }
            });
          }
        }
      } catch (err) {
        if (!(err instanceof DOMException && err.name === "SecurityError") && !(err instanceof SyntaxError)) {
          console.warn("Could not restore form draft", err);
        }
      }
    }
    select.addEventListener("change", () => {
      if (isFilterForm && form) {
        const ms = form.querySelector('select[name="milestoneId"]:not([data-milestone-source])');
        if (ms) { ms.value = ""; }
      }
    }, { signal: pageListeners.signal });
    const triggerBtn = form ? form.querySelector("[data-project-reload-trigger]") : null;
    if (triggerBtn) {
      triggerBtn.addEventListener("click", () => {
        const target = select.dataset.projectReload;
        if (!target || !select.value) { return; }
        const url = new URL(target, window.location.href);
        if (url.origin !== window.location.origin) { return; }
        if (!isFilterForm && form) {
          const snapshot = {};
          new FormData(form).forEach((val, key) => {
            if (typeof val === "string" && key !== "_csrf" && key !== "operationKey" && key !== "project" && key !== "milestoneIds") {
              snapshot[key] = val;
            }
          });
          try {
            window.sessionStorage.setItem(draftKey, JSON.stringify(snapshot));
          } catch (err) {
            if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
              console.warn("Could not preserve form draft across project switch", err);
            }
          }
        }
        url.searchParams.set("project", select.value);
        window.location.assign(url.toString());
      }, { signal: pageListeners.signal });
    }
  });

  const oauthConsentForm = document.getElementById("oauth-consent-form");
  if (oauthConsentForm) {
    oauthConsentForm.addEventListener("submit", () => {
      const modeInput = oauthConsentForm.querySelector('input[name="handoffMode"]');
      if (modeInput) { modeInput.value = "page"; }
    }, { signal: pageListeners.signal });
    // the closed group of a project counts its chosen permissions, so a choice is visible without opening the group
    syncSensitiveRuleWarnings(oauthConsentForm);
    oauthConsentForm.addEventListener("change", (event) => {
      syncSensitiveRuleWarnings(oauthConsentForm);
      const group = event.target.closest?.(".oauth-project-scopes");
      syncOAuthProjectChosen(group);
    }, { signal: pageListeners.signal });
  }
  // OAuth: the credentials of a new client are shown once; the panel takes the focus, and a secret must be confirmed as
  // stored before the panel can be closed.
  const secretPanel = document.querySelector("[data-secret-once]");
  if (secretPanel) {
    const saved = secretPanel.querySelector("[data-secret-saved]");
    const close = secretPanel.querySelector("[data-secret-close]");
    if (saved) {
      saved.addEventListener("change", () => { close.disabled = !saved.checked; }, { signal: pageListeners.signal });
    }
    close.addEventListener("click", () => {
      if (close.disabled) { return; }
      secretPanel.remove();
      document.getElementById("oauth-clients-heading")?.focus();
    }, { signal: pageListeners.signal });
    if (!document.querySelector("dialog[open]")) { secretPanel.querySelector("h2")?.focus({ preventScroll: true }); }
  }

  const oauthCompleteLink = document.getElementById("oauth-complete-link");
  if (oauthCompleteLink && oauthCompleteLink.href) {
    window.location.replace(oauthCompleteLink.href);
  }

  // 14. Compact list filter sheet + removable active filter chips (same GET form & URL)
  function labelForControl(form, control) {
    if (control.id) {
      const label = form.querySelector(`label[for="${CSS.escape(control.id)}"]`);
      if (label) { return label.textContent.trim(); }
    }
    const field = control.closest(".filter-field, .filter-field-check");
    const fallbackLabel = field?.querySelector("label, .filter-label");
    return fallbackLabel ? fallbackLabel.textContent.trim() : control.name;
  }

  function activeFiltersOf(form) {
    const ignored = new Set(["size", "dateZone", "sort", "direction", "dateField"]);
    const entries = [];
    const controls = form.querySelectorAll("select[name], input[name]:not([type='hidden']):not([type='submit'])");
    controls.forEach((control) => {
      if (control.disabled || !control.name || ignored.has(control.name)) { return; }
      if (control.type === "checkbox") {
        if (control.checked) {
          entries.push({ control, label: labelForControl(form, control), display: "" });
        }
        return;
      }
      const val = (control.value || "").trim();
      if (!val) { return; }
      let display = val;
      if (control.tagName === "SELECT") {
        const selected = control.options[control.selectedIndex];
        display = selected ? selected.textContent.trim() : val;
      }
      entries.push({ control, label: labelForControl(form, control), display });
    });
    return entries;
  }

  document.querySelectorAll("form.list-filters").forEach((form, index) => {
    if (form.dataset.compactFiltersBound === "true") { return; }
    form.dataset.compactFiltersBound = "true";

    const bar = document.createElement("div");
    bar.className = "filter-compact-bar";
    bar.dataset.filterCompactBar = String(index);

    const row = document.createElement("div");
    row.className = "filter-compact-row";

    const active = activeFiltersOf(form);
    const primarySource = form.querySelector('input[type="search"]')
      || form.querySelector('input[name="q"]')
      || form.querySelector('input[type="text"]')
      || form.querySelector('select[name="project"]');
    if (primarySource && (primarySource.tagName === "INPUT" || primarySource.tagName === "SELECT")) {
      const primaryWrap = document.createElement("div");
      primaryWrap.className = "filter-compact-primary";
      if (primarySource.tagName === "INPUT") {
        const proxy = document.createElement("input");
        proxy.type = primarySource.type === "search" ? "search" : "text";
        proxy.value = primarySource.value;
        proxy.placeholder = primarySource.placeholder || labelForControl(form, primarySource);
        proxy.setAttribute("aria-label", labelForControl(form, primarySource));
        proxy.setAttribute("enterkeyhint", "search");
        proxy.addEventListener("input", () => { primarySource.value = proxy.value; });
        proxy.addEventListener("keydown", (event) => {
          if (event.key === "Enter" && !imeComposing && !event.isComposing && event.keyCode !== 229) {
            event.preventDefault();
            primarySource.value = proxy.value;
            form.requestSubmit();
          }
        });
        primaryWrap.appendChild(proxy);
      } else {
        const proxy = document.createElement("select");
        proxy.setAttribute("aria-label", labelForControl(form, primarySource));
        Array.from(primarySource.options).forEach((opt) => {
          proxy.appendChild(new Option(opt.textContent, opt.value, opt.defaultSelected, opt.selected));
        });
        proxy.addEventListener("change", () => {
          primarySource.value = proxy.value;
          primarySource.dispatchEvent(new Event("change", { bubbles: true }));
          form.requestSubmit();
        });
        primaryWrap.appendChild(proxy);
      }
      row.appendChild(primaryWrap);
    }

    const trigger = document.createElement("button");
    trigger.type = "button";
    trigger.className = "secondary filter-sheet-trigger";
    trigger.dataset.filterSheetOpen = String(index);
    const baseOpenLabel = toastRegion?.dataset.filterOpen || "Filters";
    const countOpenPattern = toastRegion?.dataset.filterOpenCount || "Filters ({0})";
    trigger.textContent = active.length > 0 ? countOpenPattern.replace("{0}", String(active.length)) : baseOpenLabel;
    row.appendChild(trigger);
    bar.appendChild(row);

    if (active.length > 0) {
      const chips = document.createElement("div");
      chips.className = "filter-chips";
      const removePattern = toastRegion?.dataset.filterRemoveChip || "Remove filter {0}";
      active.forEach(({ control, label, display }) => {
        const chip = document.createElement("span");
        chip.className = "filter-chip";

        const text = document.createElement("span");
        text.className = "filter-chip-label";
        text.textContent = display ? `${label}: ${display}` : label;

        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "filter-chip-remove";
        removeBtn.setAttribute("aria-label", removePattern.replace("{0}", label));
        removeBtn.textContent = "×";
        removeBtn.addEventListener("click", () => {
          if (control.type === "checkbox") { control.checked = false; }
          else { control.value = ""; }
          control.dispatchEvent(new Event("change", { bubbles: true }));
          form.requestSubmit();
        });

        chip.append(text, removeBtn);
        chips.appendChild(chip);
      });
      bar.appendChild(chips);
    }

    const anchor = document.createComment("filter-form-anchor");
    form.parentNode.insertBefore(bar, form);
    form.parentNode.insertBefore(anchor, form);
    form.classList.add("is-compact-enhanced");

    const sheetId = `modal-list-filters-${index}`;
    const sheet = document.createElement("dialog");
    sheet.id = sheetId;
    sheet.className = "modal-dialog modal-dialog-sheet";
    sheet.setAttribute("data-filter-sheet", "");
    sheet.setAttribute("aria-labelledby", `${sheetId}-title`);

    const header = document.createElement("div");
    header.className = "modal-header";
    const titleGroup = document.createElement("div");
    titleGroup.className = "modal-title-group";
    const heading = document.createElement("h2");
    heading.id = `${sheetId}-title`;
    heading.textContent = toastRegion?.dataset.filterSheetTitle || "Filter list";
    titleGroup.appendChild(heading);

    const closeBtn = document.createElement("button");
    closeBtn.type = "button";
    closeBtn.className = "ghost btn-sm modal-close";
    closeBtn.setAttribute("data-modal-close", "");
    closeBtn.setAttribute("aria-label", toastRegion?.dataset.filterClose || "Close");
    closeBtn.textContent = "×";
    header.append(titleGroup, closeBtn);

    const body = document.createElement("div");
    body.className = "modal-body";
    sheet.append(header, body);
    document.getElementById("main")?.appendChild(sheet);
    bindDialogBehavior(sheet);

    const restoreForm = () => {
      if (anchor.parentNode && form.parentNode === body) {
        anchor.parentNode.insertBefore(form, anchor.nextSibling);
      }
    };
    sheet.addEventListener("close", restoreForm);
    form.addEventListener("submit", () => {
      if (sheet.open) { closeModal(sheet, { force: true }); }
    });
    trigger.addEventListener("click", () => {
      body.appendChild(form);
      openModal(sheet, trigger);
    });
  });

  // 15. Status-change form double-submit guard & verification waiver sync
  const statusForm = document.getElementById("status-change-form");
  if (statusForm) {
    const statusSubmit = document.getElementById("status-submit");
    const resetStatusForm = () => {
      delete statusForm.dataset.submitting;
      if (statusSubmit) {
        statusSubmit.disabled = false;
      }
    };
    statusForm.addEventListener("veridger:write-failed", resetStatusForm, { signal: pageListeners.signal });
    const statusDialog = statusForm.closest("dialog");
    if (statusDialog) {
      statusDialog.addEventListener("close", resetStatusForm, { signal: pageListeners.signal });
    }
    statusForm.addEventListener("submit", (event) => {
      if (statusForm.dataset.submitting === "true") {
        event.preventDefault();
        return;
      }
      statusForm.dataset.submitting = "true";
      if (statusSubmit) {
        statusSubmit.disabled = true;
        if (statusSubmit.dataset.busyText) { statusSubmit.textContent = statusSubmit.dataset.busyText; }
      }
    }, { capture: true, signal: pageListeners.signal });
  }

  // Completion without a passing verification or met test scope: warn before sending, offer waiver reason(s), and name the button after it.
  const verificationNote = document.getElementById("status-verification-note");
  const testsNote = document.getElementById("status-tests-note");
  const statusTarget = document.getElementById("status-to");
  if ((verificationNote || testsNote) && statusTarget) {
    const waiverField = document.getElementById("status-waiver-field");
    const waiver = document.getElementById("status-waiver");
    const testsWaiverField = document.getElementById("status-tests-waiver-field");
    const testsWaiver = document.getElementById("status-tests-waiver");
    const submit = document.getElementById("status-submit");
    const sync = () => {
      const completingVerification = Boolean(verificationNote) && statusTarget.value === verificationNote.dataset.completionState;
      const completingTests = Boolean(testsNote) && statusTarget.value === testsNote.dataset.completionState;
      if (verificationNote) { verificationNote.hidden = !completingVerification; }
      if (waiverField) { waiverField.hidden = !completingVerification; }
      if (testsNote) { testsNote.hidden = !completingTests; }
      if (testsWaiverField) { testsWaiverField.hidden = !completingTests; }
      if (submit && statusForm?.dataset.submitting !== "true") {
        const verWaived = completingVerification && waiver && waiver.value.trim() !== "";
        const tstWaived = completingTests && testsWaiver && testsWaiver.value.trim() !== "";
        if (verWaived) {
          submit.textContent = submit.dataset.labelWaived;
        } else if (tstWaived && submit.dataset.labelTestsWaived) {
          submit.textContent = submit.dataset.labelTestsWaived;
        } else {
          submit.textContent = submit.dataset.labelDefault;
        }
      }
    };
    statusTarget.addEventListener("change", sync, { signal: pageListeners.signal });
    if (waiver) { waiver.addEventListener("input", sync, { signal: pageListeners.signal }); }
    if (testsWaiver) { testsWaiver.addEventListener("input", sync, { signal: pageListeners.signal }); }
    sync();
  }
  const rulesNote = document.getElementById("status-rules-note");
  if (rulesNote && statusTarget) {
    const syncRulesNote = () => {
      rulesNote.hidden = statusTarget.value !== rulesNote.dataset.completionState;
    };
    statusTarget.addEventListener("change", syncRulesNote, { signal: pageListeners.signal });
    syncRulesNote();
  }
  const verificationRefused = document.getElementById("status-verification-refused");
  if (verificationRefused) { verificationRefused.focus(); }
  const testsRefused = document.getElementById("status-tests-refused");
  if (testsRefused) { testsRefused.focus(); }

  // 16. Long code / JSON preview collapse (> 400 lines -> 40-line preview + toggle, no nested vertical scroll)
  document.querySelectorAll("#main pre").forEach((pre) => {
    if (pre.dataset.previewBound === "true") { return; }
    const fullText = pre.textContent || "";
    const lines = fullText.split(/\r?\n/);
    if (lines.length <= 400) { return; }
    pre.dataset.previewBound = "true";
    const previewText = lines.slice(0, 40).join("\n");
    let expanded = false;
    pre.textContent = previewText;

    const wrap = document.createElement("div");
    wrap.className = "code-preview-block";
    pre.parentNode.insertBefore(wrap, pre);
    wrap.appendChild(pre);

    const toggle = document.createElement("button");
    toggle.type = "button";
    toggle.className = "secondary btn-sm code-preview-toggle";
    const showAllLabel = (toastRegion?.dataset.previewShowAll || "Show all ({0} lines)")
      .replace("{0}", String(lines.length));
    const collapseLabel = toastRegion?.dataset.previewCollapse || "Show first 40 lines";
    toggle.textContent = showAllLabel;
    toggle.setAttribute("aria-expanded", "false");
    toggle.addEventListener("click", () => {
      expanded = !expanded;
      pre.textContent = expanded ? fullText : previewText;
      toggle.textContent = expanded ? collapseLabel : showAllLabel;
      toggle.setAttribute("aria-expanded", String(expanded));
    });
    wrap.appendChild(toggle);
  });

  // System updates: immediate feedback on submit and lightweight status polling while staging or awaiting host updater.
  const applyUpdateForm = document.getElementById("apply-update-form");
  if (applyUpdateForm) {
    const submitBtn = applyUpdateForm.querySelector('button[type="submit"]');
    const defaultSubmitText = submitBtn ? submitBtn.textContent : "";
    const resetApplyUpdateModal = () => {
      delete applyUpdateForm.dataset.submitting;
      if (submitBtn) {
        submitBtn.disabled = false;
        submitBtn.textContent = defaultSubmitText;
      }
      const dialog = applyUpdateForm.closest("dialog");
      if (dialog) {
        delete dialog.dataset.modalLocked;
        dialog.querySelectorAll("[data-modal-close]").forEach((btn) => { btn.disabled = false; });
        const statusEl = dialog.querySelector("[data-update-modal-status]");
        if (statusEl) {
          statusEl.textContent = "";
          statusEl.hidden = true;
        }
      }
    };
    applyUpdateForm.addEventListener("veridger:write-failed", resetApplyUpdateModal, { signal: pageListeners.signal });
    const applyDialog = applyUpdateForm.closest("dialog");
    if (applyDialog) {
      applyDialog.addEventListener("close", resetApplyUpdateModal, { signal: pageListeners.signal });
    }
    applyUpdateForm.addEventListener("submit", (event) => {
      if (applyUpdateForm.dataset.submitting === "true") {
        event.preventDefault();
        return;
      }
      applyUpdateForm.dataset.submitting = "true";
      if (submitBtn) {
        submitBtn.disabled = true;
        if (submitBtn.dataset.busyText) { submitBtn.textContent = submitBtn.dataset.busyText; }
      }
      const dialog = applyUpdateForm.closest("dialog");
      if (dialog) {
        dialog.dataset.modalLocked = "true";
        dialog.querySelectorAll("[data-modal-close]").forEach((btn) => { btn.disabled = true; });
        const statusEl = dialog.querySelector("[data-update-modal-status]");
        if (statusEl && applyUpdateForm.dataset.submittingStatus) {
          statusEl.textContent = applyUpdateForm.dataset.submittingStatus;
          statusEl.hidden = false;
        }
      }
    }, { capture: true, signal: pageListeners.signal });
  }

  const updateCard = document.querySelector("[data-update-status-url]");
  if (updateCard) {
    const initialState = updateCard.dataset.updateState || "";
    const initialVersion = updateCard.dataset.updateVersion || "";
    if (initialState === "STAGING" || initialState === "PENDING") {
      const statusUrl = updateCard.dataset.updateStatusUrl;
      const progressText = updateCard.querySelector("[data-update-progress] p");
      const pollAbort = new AbortController();
      let timerId = 0;
      let pollFailures = 0;
      const stopPoll = () => {
        if (timerId) { window.clearTimeout(timerId); timerId = 0; }
        pollAbort.abort();
      };
      const triggerReload = (detail) => {
        stopPoll();
        const reloadEvent = new CustomEvent("veridger:update-reload", {
          bubbles: true,
          cancelable: true,
          detail
        });
        if (updateCard.dispatchEvent(reloadEvent)) {
          window.location.reload();
        }
      };
      document.addEventListener("veridger:before-page", stopPoll, { once: true, signal: pageListeners.signal });
      const poll = async () => {
        if (pollAbort.signal.aborted) { return; }
        try {
          const res = await fetch(statusUrl, {
            cache: "no-store",
            headers: { Accept: "application/json" },
            signal: pollAbort.signal
          });
          if (res.status === 401 || res.status === 403 || res.redirected) {
            triggerReload({ state: "UNAUTHORIZED", status: res.status });
            return;
          }
          let pollDelayMs = 2000;
          if (res.ok) {
            pollFailures = 0;
            const snap = await res.json();
            if (snap.state !== initialState || (snap.currentVersion && snap.currentVersion !== initialVersion)) {
              triggerReload(snap);
              return;
            }
          } else if (res.status >= 500) {
            pollFailures = Math.min(pollFailures + 1, 4);
            pollDelayMs = Math.min(2000 * Math.pow(2, pollFailures - 1), 15000);
            if (progressText && updateCard.dataset.updateRestarting) {
              progressText.textContent = updateCard.dataset.updateRestarting;
            }
          }
          if (!pollAbort.signal.aborted) {
            timerId = window.setTimeout(poll, pollDelayMs);
          }
        } catch (err) {
          if (pollAbort.signal.aborted) { return; }
          console.warn("Update status poll failed; backing off", err);
          pollFailures = Math.min(pollFailures + 1, 4);
          if (progressText && updateCard.dataset.updateRestarting) {
            progressText.textContent = updateCard.dataset.updateRestarting;
          }
          if (!pollAbort.signal.aborted) {
            timerId = window.setTimeout(poll, Math.min(2000 * Math.pow(2, pollFailures - 1), 15000));
          }
        }
      };
      timerId = window.setTimeout(poll, 2000);
    }
  }

  // 15. Overview inline attention card drilldown (no page navigation)
  const attentionSection = document.getElementById("attention");
  if (attentionSection && attentionSection.dataset.attentionApi && attentionSection.dataset.attentionBound !== "true") {
    attentionSection.dataset.attentionBound = "true";
    const apiUrl = attentionSection.dataset.attentionApi;
    const projectScope = attentionSection.dataset.attentionProject || "";
    const rowCountPattern = attentionSection.dataset.rowCountPattern || "{0}";
    const countDisplay = document.getElementById("attention-row-count");
    const tableWrap = document.getElementById("attention-table-wrap");
    const toolbar = document.getElementById("attention-filter-toolbar");
    const toolbarLabel = document.getElementById("attention-filter-label");
    const toolbarAllLink = document.getElementById("attention-filter-open-list");
    const resetChipBtn = document.getElementById("attention-filter-reset");
    const chips = Array.from(attentionSection.querySelectorAll("[data-attention-chip]"));
    let activeKind = attentionSection.dataset.selectedKind || "";
    let fetchCtrl = null;
    let requestSeq = 0;

    function buildAttentionPageHref(kind) {
      const nextUrl = new URL(window.location.href);
      if (projectScope) { nextUrl.searchParams.set("project", projectScope); }
      if (kind) { nextUrl.searchParams.set("attentionKind", kind); }
      else { nextUrl.searchParams.delete("attentionKind"); }
      nextUrl.hash = "attention";
      return nextUrl.pathname + nextUrl.search + nextUrl.hash;
    }

    function clearAttentionError() {
      attentionSection.querySelector("[data-attention-error]")?.remove();
    }

    function showAttentionError() {
      const msg = document.getElementById("navigation-status")?.dataset.loadFailed || "Could not load the page.";
      showToast(msg);
      clearAttentionError();
      const banner = document.createElement("p");
      banner.className = "alert alert-danger";
      banner.setAttribute("role", "alert");
      banner.dataset.attentionError = "true";
      banner.textContent = msg;
      if (tableWrap && tableWrap.parentElement) {
        tableWrap.parentElement.insertBefore(banner, tableWrap);
      } else {
        attentionSection.prepend(banner);
      }
    }

    function syncAttentionChips(kind) {
      activeKind = kind || "";
      chips.forEach((chip) => {
        const chipKind = chip.dataset.attentionKind || "";
        const selected = activeKind !== "" && chipKind === activeKind;
        if (selected) { chip.setAttribute("aria-current", "true"); }
        else { chip.removeAttribute("aria-current"); }
        chip.classList.toggle("count-chip-selected", selected);
        chip.href = buildAttentionPageHref(selected ? "" : chipKind);
      });
      if (resetChipBtn && resetChipBtn.tagName === "A") {
        resetChipBtn.href = buildAttentionPageHref("");
      }
    }

    async function loadAttentionKind(nextKind) {
      if (!tableWrap || !window.VeridgerGrid) { return { ok: false, aborted: false }; }
      if (fetchCtrl) { fetchCtrl.abort(); }
      const localCtrl = new AbortController();
      const localSeq = ++requestSeq;
      fetchCtrl = localCtrl;
      clearAttentionError();
      const params = new URLSearchParams();
      if (projectScope) { params.set("project", projectScope); }
      if (nextKind) { params.set("kind", nextKind); }
      const url = apiUrl + (params.toString() ? "?" + params.toString() : "");
      tableWrap.setAttribute("aria-busy", "true");
      try {
        const resp = await fetch(url, {
          headers: { Accept: "application/json" },
          credentials: "same-origin",
          signal: localCtrl.signal
        });
        if (localSeq !== requestSeq || localCtrl.signal.aborted) { return { ok: true, aborted: true }; }
        const contentType = (resp.headers.get("content-type") || "").toLowerCase();
        if (resp.status === 401 || resp.status === 403 || (resp.redirected && !contentType.includes("application/json"))) {
          window.location.assign(resp.url || window.location.href);
          return { ok: true, aborted: false };
        }
        if (!resp.ok) {
          showAttentionError();
          return { ok: false, aborted: false };
        }
        const data = await resp.json();
        if (localSeq !== requestSeq || localCtrl.signal.aborted) { return { ok: true, aborted: true }; }
        const replaced = window.VeridgerGrid.replaceAttentionRows(tableWrap, data.items || []);
        if (!replaced) {
          showAttentionError();
          return { ok: false, aborted: false };
        }
        syncAttentionChips(data.kind || "");
        if (countDisplay) {
          const itemCount = (data.items || []).length;
          countDisplay.textContent = rowCountPattern.replace("{0}", String(itemCount) + (data.truncated ? "+" : ""));
        }
        if (toolbar) {
          toolbar.hidden = !data.kind;
        }
        if (toolbarLabel) {
          toolbarLabel.textContent = data.kindLabel || "";
        }
        if (toolbarAllLink) {
          const safeAllHref = window.VeridgerGrid.isSafeInternalHref(data.allHref) ? data.allHref : "";
          if (safeAllHref) {
            toolbarAllLink.href = safeAllHref;
            toolbarAllLink.hidden = false;
          } else {
            toolbarAllLink.hidden = true;
          }
        }
        if (window.history && window.history.replaceState) {
          const nextUrl = new URL(window.location.href);
          if (data.kind) { nextUrl.searchParams.set("attentionKind", data.kind); }
          else { nextUrl.searchParams.delete("attentionKind"); }
          window.history.replaceState(window.history.state, "", nextUrl);
          document.dispatchEvent(new CustomEvent("veridger:url-replaced"));
        }
        return { ok: true, aborted: false };
      } catch (err) {
        if ((err && err.name === "AbortError") || localSeq !== requestSeq || localCtrl.signal.aborted) {
          return { ok: true, aborted: true };
        }
        console.error("Failed to load attention drilldown", err);
        showAttentionError();
        return { ok: false, aborted: false };
      } finally {
        if (localSeq === requestSeq) {
          if (fetchCtrl === localCtrl) { fetchCtrl = null; }
          tableWrap.removeAttribute("aria-busy");
        }
      }
    }

    chips.forEach((chip) => {
      chip.addEventListener("click", (event) => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) { return; }
        event.preventDefault();
        const clicked = chip.dataset.attentionKind || "";
        const targetKind = clicked === activeKind ? "" : clicked;
        void loadAttentionKind(targetKind);
      });
    });

    if (resetChipBtn) {
      resetChipBtn.addEventListener("click", (event) => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) { return; }
        event.preventDefault();
        void loadAttentionKind("");
      });
    }

    const abortPending = () => {
      requestSeq += 1;
      if (fetchCtrl) { fetchCtrl.abort(); fetchCtrl = null; }
    };
    document.addEventListener("veridger:before-page", abortPending, { once: true, signal: pageListeners.signal });
    syncAttentionChips(activeKind);
  }

  // Client-side UTF-8 byte length validation for inputs carrying data-max-utf8-bytes (e.g. test_ref <= 512 bytes)
  if (typeof TextEncoder === "function") {
    const utf8Encoder = new TextEncoder();
    document.querySelectorAll("input[data-max-utf8-bytes], textarea[data-max-utf8-bytes]").forEach((input) => {
      const limit = Number.parseInt(input.dataset.maxUtf8Bytes || "", 10);
      if (!Number.isFinite(limit) || limit <= 0) { return; }
      const validateBytes = () => {
        const bytes = utf8Encoder.encode(input.value || "").length;
        input.setCustomValidity(bytes > limit ? (input.dataset.maxUtf8Msg || ("Maximum " + limit + " UTF-8 bytes.")) : "");
      };
      input.addEventListener("input", validateBytes, { signal: pageListeners.signal });
      validateBytes();
    });
  }
  // Reusable destructive-action confirmation modal (capture phase runs before SPA submit interceptor)
  const confirmActionDialog = document.getElementById("modal-confirm-action");
  if (confirmActionDialog) {
    let pendingConfirmForm = null;
    let pendingConfirmSubmitter = null;
    const titleEl = document.getElementById("modal-confirm-action-title");
    const bodyEl = document.getElementById("modal-confirm-action-body");
    const cancelBtn = confirmActionDialog.querySelector("[data-confirm-cancel]");
    const acceptBtn = confirmActionDialog.querySelector("[data-confirm-accept]");

    document.addEventListener("submit", (event) => {
      const form = event.target;
      if (!(form instanceof HTMLFormElement) || !form.dataset.confirmTitle) { return; }
      if (form.dataset.confirmAccepted === "1") {
        delete form.dataset.confirmAccepted;
        return;
      }
      event.preventDefault();
      event.stopImmediatePropagation();
      pendingConfirmForm = form;
      pendingConfirmSubmitter = event.submitter || null;
      if (titleEl) { titleEl.textContent = form.dataset.confirmTitle; }
      if (bodyEl) { bodyEl.textContent = form.dataset.confirmBody || ""; }
      if (acceptBtn) { acceptBtn.textContent = form.dataset.confirmSubmit || acceptBtn.textContent; }
      openModal(confirmActionDialog, event.submitter || form);
      if (cancelBtn) { cancelBtn.focus(); }
    }, { capture: true, signal: pageListeners.signal });

    if (acceptBtn) {
      acceptBtn.addEventListener("click", () => {
        if (confirmActionDialog.dataset.modalLocked === "true") { return; }
        const targetForm = pendingConfirmForm;
        const targetSubmitter = pendingConfirmSubmitter;
        pendingConfirmForm = null;
        pendingConfirmSubmitter = null;
        confirmActionDialog.dataset.modalLocked = "true";
        confirmActionDialog.querySelectorAll("[data-modal-close], [data-confirm-accept]").forEach((btn) => {
          btn.disabled = true;
        });
        const unlock = () => {
          delete confirmActionDialog.dataset.modalLocked;
          confirmActionDialog.querySelectorAll("[data-modal-close], [data-confirm-accept]").forEach((btn) => {
            btn.disabled = false;
          });
        };
        if (targetForm) {
          targetForm.addEventListener("veridger:write-failed", unlock, { once: true, signal: pageListeners.signal });
          unlock();
          closeModal(confirmActionDialog, { force: true });
          targetForm.dataset.confirmAccepted = "1";
          if (targetSubmitter && targetForm.contains(targetSubmitter)) {
            targetForm.requestSubmit(targetSubmitter);
          } else {
            targetForm.requestSubmit();
          }
        } else {
          unlock();
          closeModal(confirmActionDialog, { force: true });
        }
      }, { signal: pageListeners.signal });
    }
  }

  // Waiver decision modal & carry-over distinct default milestone wiring
  document.addEventListener("click", (event) => {
    const waiverBtn = event.target.closest('[data-modal-open="modal-waiver-decide"]');
    if (waiverBtn) {
      const form = document.getElementById("waiver-decide-form");
      const subtitle = document.getElementById("modal-waiver-decide-subtitle");
      const versionInput = document.getElementById("waiver-decide-version");
      const opKeyInput = document.getElementById("waiver-decide-opkey");
      const reasonInput = document.getElementById("waiver-decide-reason");
      if (form && waiverBtn.dataset.waiverAction) { form.action = waiverBtn.dataset.waiverAction; }
      if (subtitle) {
        subtitle.textContent = [waiverBtn.dataset.waiverCase, waiverBtn.dataset.waiverTitle].filter(Boolean).join(" — ");
      }
      if (versionInput && waiverBtn.dataset.waiverVersion != null) { versionInput.value = waiverBtn.dataset.waiverVersion; }
      if (opKeyInput && waiverBtn.dataset.waiverOpkey != null) { opKeyInput.value = waiverBtn.dataset.waiverOpkey; }
      if (reasonInput) { reasonInput.value = ""; }
    }
    const carryBtn = event.target.closest('[data-modal-open="modal-tests-carry-over"]');
    if (carryBtn) {
      const fromSel = document.getElementById("carry-from-ms");
      const toSel = document.getElementById("carry-to-ms");
      if (fromSel && toSel && fromSel.value === toSel.value && fromSel.options.length >= 2) {
        const alt = Array.from(fromSel.options).find((opt) => opt.value !== toSel.value);
        if (alt) { fromSel.value = alt.value; }
      }
    }
  }, { capture: true, signal: pageListeners.signal });
}

function initializeMilestoneFilter(source) {
  const select = source.form?.querySelector("select[data-options-url]");
  if (!select) return;

  // The milestone names of a project; a failed request is an error.
  const milestoneNames = async (project) => {
    const url = new URL(select.dataset.optionsUrl, window.location.href);
    url.searchParams.set("project", project);
    const response = await fetch(url, {cache: "no-store", headers: {Accept: "application/json"}});
    if (!response.ok) throw new Error("Milestone choices request failed");
    return response.json();
  };
  let revision = 0;
  source.addEventListener("change", async () => {
    const request = ++revision;
    const placeholder = new Option(source.value ? select.dataset.any : select.dataset.unscoped, "");
    select.replaceChildren(placeholder);
    select.disabled = true;
    if (!source.value) return;

    try {
      const names = await milestoneNames(source.value);
      if (revision !== request) return;
      select.append(...names.map((name) => new Option(name, name)));
      select.disabled = false;
    } catch (err) {
      console.error("Failed to load milestone options", err);
      if (revision === request) placeholder.text = select.dataset.loadError;
    }
  });
}

initializeAdminPage();
document.addEventListener("veridger:page", initializeAdminPage);
