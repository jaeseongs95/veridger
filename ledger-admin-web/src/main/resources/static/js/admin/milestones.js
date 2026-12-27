// SPDX-License-Identifier: AGPL-3.0-or-later

// Milestones: the selection in the list, the question before milestones are closed, archived or activated, the edit dialog of
// the list, the search for a record to link; the milestone choices of a filter, loaded for the chosen project; and the project
// switch of a form, which keeps what the owner typed across the reload.

import { MILESTONE_READINESS, MILESTONE_STATUS } from "./states.js";
import { addressOf, onSettledInput, parseJsonObject } from "./dom.js";
import { onModalOpen, openModal } from "./modal.js";

// The choices of the selection menu besides the states of a milestone.
const SELECT = Object.freeze({ ALL: "ALL", CLEAR: "CLEAR" });

/**
 * What the page says of the milestone that holds {@code element} (data-milestone), or null when it cannot be read.
 * @returns {{id: string, version: number, name: string, status: string, state: string, remaining: number, unverified: number, hidden: string,
 *   work: string, criteria: string, tests: string}|null}
 */
function milestoneOf(element) {
  const read = parseJsonObject(element.closest("[data-milestone]")?.dataset.milestone, "a milestone");
  return read.ok && read.value.id ? read.value : null;
}

const fill = (pattern, ...values) => values.reduce((text, value, i) => text.replace(`{${i}}`, () => String(value)), pattern || "");

function listItem(text) {
  const item = document.createElement("li");
  item.textContent = text;
  return item;
}

function hiddenInput(name, value) {
  const input = document.createElement("input");
  input.type = "hidden";
  input.name = name;
  input.value = String(value);
  return input;
}

/** Shows {@code text} in the part of the dialog that {@code selector} names, or hides the part when there is none. */
function say(dialog, selector, text) {
  const part = dialog.querySelector(selector);
  part.textContent = text;
  part.hidden = !text;
}

function sayOne(dialog, milestone, textOf) {
  say(dialog, "[data-ms-left]", milestone.remaining > 0 ? fill(textOf("left"), milestone.remaining)
    : milestone.state === MILESTONE_READINESS.EMPTY ? dialog.dataset.empty : "");
  const list = dialog.querySelector("[data-ms-left-list]");
  list.replaceChildren(...[milestone.work, milestone.criteria, milestone.tests].filter(Boolean).map(listItem));
  list.hidden = list.children.length === 0;
}

function sayMany(dialog, milestones, archived) {
  dialog.querySelectorAll("[data-ms-group]").forEach((group) => {
    const members = milestones.filter((milestone) => milestone.state === group.dataset.msGroup);
    const heading = group.querySelector("[data-ms-group-title]");
    group.hidden = members.length === 0;
    heading.textContent = fill(heading.dataset.pattern, members.length);
    group.querySelector("[data-ms-group-list]").replaceChildren(...members.map((milestone) => {
      const left = milestone.remaining > 0 ? fill(dialog.dataset.stays, milestone.name, milestone.remaining)
        : milestone.state === MILESTONE_READINESS.EMPTY ? fill(dialog.dataset.nothing, milestone.name) : milestone.name;
      return listItem(archived && milestone.hidden ? `${left}. ${milestone.hidden}` : left);
    }));
  });
}

/**
 * Asks before {@code milestones} get the status {@code target}, and says what stays open. {@code single} is the action of one
 * milestone; {@code skipped} selected ones have that status already.
 */
function askLifecycle(dialog, target, milestones, { single = false, skipped = 0, trigger }) {
  const form = dialog.querySelector("#milestone-lifecycle-modal-form");
  const data = dialog.dataset;
  // the texts of the target status: data-title-closed, data-note-archived, ...
  const suffix = target.charAt(0) + target.slice(1).toLowerCase();
  const textOf = (kind) => data[kind + suffix];
  const changes = target !== MILESTONE_STATUS.ACTIVE;
  const remaining = changes ? milestones.reduce((sum, milestone) => sum + milestone.remaining, 0) : 0;
  const unverified = changes ? milestones.reduce((sum, milestone) => sum + milestone.unverified, 0) : 0;
  const count = milestones.length;

  dialog.querySelector("#modal-milestone-lifecycle-title").textContent = single
    ? fill(textOf("title"), milestones[0].name) : fill(textOf("titles"), count);
  dialog.querySelector("[data-ms-one]").hidden = !single;
  dialog.querySelector("[data-ms-many]").hidden = single;
  if (single) { sayOne(dialog, milestones[0], textOf); } else { sayMany(dialog, milestones, target === MILESTONE_STATUS.ARCHIVED); }
  say(dialog, "[data-ms-hidden]", single && target === MILESTONE_STATUS.ARCHIVED ? milestones[0].hidden : "");
  say(dialog, "[data-ms-unverified]", unverified > 0 ? fill(data.unverified, unverified) : "");
  say(dialog, "[data-ms-skipped]", skipped > 0 ? fill(data.skipped, skipped) : "");
  say(dialog, "[data-ms-note]", [single ? "" : data.notes, textOf("note")].filter(Boolean).join(" "));
  dialog.querySelector("[data-ms-modal-submit]").textContent = single
    ? fill(textOf(remaining > 0 ? "submitLeft" : "submit"), remaining)
    : remaining > 0 ? fill(textOf("submitsLeft"), remaining, count) : fill(textOf("submits"), count);

  form.setAttribute("action", single ? data.singleAction : data.bulkAction);
  dialog.querySelector("[data-ms-modal-status]").value = target;
  dialog.querySelector("[data-ms-modal-force]").value =
    String(changes && milestones.some((milestone) => milestone.state !== MILESTONE_READINESS.READY_TO_CLOSE));
  const inputs = dialog.querySelector("[data-ms-modal-inputs]");
  inputs.replaceChildren();
  const field = single ? "milestoneId" : "milestoneIds";
  // the page of one milestone names it in the form already
  const named = form.querySelector(`input[name="${field}"]`) !== null;
  // each milestone goes with the version that the question was asked about
  inputs.replaceChildren(...milestones.flatMap((milestone) => [
    ...(named ? [] : [hiddenInput(field, milestone.id)]),
    hiddenInput(single ? "version" : "versions", milestone.version),
  ]));
  openModal(dialog, trigger);
}

/** Connects the question before the milestones of the page are closed, archived or activated. */
export function connectMilestoneLifecycle(signal) {
  const dialog = document.getElementById("modal-milestone-lifecycle");
  if (!dialog) { return; }
  // One milestone is closed or archived without a question only when that leaves nothing behind.
  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (!form.matches("form[data-milestone-single-form]")) { return; }
    const target = form.dataset.targetStatus;
    const milestone = milestoneOf(form);
    if (target === MILESTONE_STATUS.ACTIVE || !milestone) { return; }
    const hides = target === MILESTONE_STATUS.ARCHIVED && milestone.hidden;
    if (milestone.state === MILESTONE_READINESS.READY_TO_CLOSE && milestone.unverified === 0 && !hides) { return; }
    event.preventDefault();
    askLifecycle(dialog, target, [milestone], { single: true, trigger: event.submitter || form });
  }, { capture: true, signal });
}

/** Connects the selection of the milestone list ([data-milestone-list]) with the bar of its actions. */
export function connectMilestoneSelection(root) {
  const max = Number(root.dataset.maxBulk);
  const bar = root.querySelector("[data-milestone-selection]");
  const count = root.querySelector("[data-milestone-selected-count]");
  const limit = root.querySelector("[data-milestone-limit]");
  if (!bar || !count || !limit) { return; }
  const boxes = Array.from(root.querySelectorAll("input.milestone-select-box"));
  const actions = Array.from(root.querySelectorAll("[data-milestone-bulk-action]"));
  const selected = () => boxes.filter((box) => box.checked).map(milestoneOf).filter(Boolean);

  const sync = (capped) => {
    const milestones = selected();
    bar.hidden = milestones.length === 0;
    count.textContent = milestones.length > 0 ? fill(root.dataset.selectedPattern, milestones.length) : "";
    limit.textContent = capped ? fill(root.dataset.limitPattern, max) : "";
    actions.forEach((button) => {
      button.disabled = milestones.every((milestone) => milestone.status === button.dataset.milestoneBulkAction);
    });
  };

  root.addEventListener("change", (event) => {
    if (!event.target.matches("input.milestone-select-box")) { return; }
    const capped = event.target.checked && selected().length > max;
    if (capped) { event.target.checked = false; }
    sync(capped);
  });
  root.addEventListener("click", (event) => {
    const choice = event.target.closest("[data-milestone-select]")?.dataset.milestoneSelect;
    if (choice) {
      const matching = boxes.filter((box) => choice === SELECT.ALL || milestoneOf(box)?.state === choice);
      boxes.forEach((box) => { box.checked = matching.indexOf(box) >= 0 && matching.indexOf(box) < max; });
      sync(matching.length > max);
      // the bar goes with the button that was pressed
      if (choice === SELECT.CLEAR) { root.querySelector('[popovertarget="milestone-select-menu"]').focus(); }
      return;
    }
    const button = event.target.closest("[data-milestone-bulk-action]");
    if (!button) { return; }
    const target = button.dataset.milestoneBulkAction;
    const all = selected();
    const changing = all.filter((milestone) => milestone.status !== target);
    askLifecycle(document.getElementById("modal-milestone-lifecycle"), target, changing,
      { skipped: all.length - changing.length, trigger: button });
  });
  // the browser keeps the ticks of a page that it shows again
  sync(false);
}

/** Fills the edit dialog of a milestone from the row or the page that the pressed button is in. */
export function connectMilestoneEdit() {
  onModalOpen("modal-milestone-edit", (trigger, dialog) => {
    const milestone = milestoneOf(trigger);
    if (!milestone) { return; }
    dialog.querySelectorAll("[data-milestone-field]").forEach((field) => { field.value = milestone[field.dataset.milestoneField]; });
  });
}

function candidateRow(candidate, linkedText) {
  const label = document.createElement("label");
  const choice = document.createElement("input");
  choice.type = "radio";
  choice.name = "itemId";
  choice.value = candidate.id;
  choice.disabled = candidate.linked;
  const id = document.createElement("span");
  id.className = "code";
  id.textContent = candidate.id;
  const title = document.createElement("span");
  title.textContent = candidate.title;
  const state = document.createElement("span");
  state.className = "muted";
  state.textContent = candidate.linked ? linkedText : candidate.state;
  label.append(choice, id, title, state);
  return label;
}

/** The records that a search finds; a failed request rejects. */
async function linkChoices(address, text, signal) {
  const url = new URL(address, window.location.href);
  url.searchParams.set("q", text);
  const response = await fetch(url, { cache: "no-store", headers: { Accept: "application/json" }, signal });
  if (!response.ok) { throw new Error(`The search for records to link answered ${response.status}`); }
  return response.json();
}

/** Connects the search for a record to link to the milestone (form[data-link-form]): only one that was found can be sent. */
export function connectMilestoneLink(form, signal) {
  const input = form.querySelector("[data-link-search]");
  const status = form.querySelector("[data-link-status]");
  const results = form.querySelector("[data-link-results]");
  const submit = form.querySelector("[data-link-submit]");
  const dialog = form.closest("dialog");
  let running = null;

  const search = async (chosen) => {
    running?.abort();
    const request = running = new AbortController();
    submit.disabled = true;
    if (!input.value.trim()) {
      results.replaceChildren();
      status.textContent = "";
      return;
    }
    try {
      const candidates = await linkChoices(form.dataset.candidatesUrl, input.value.trim(), request.signal);
      if (request.signal.aborted) { return; }
      results.replaceChildren(...candidates.map((candidate) => candidateRow(candidate, form.dataset.linked)));
      status.textContent = candidates.length > 0 ? fill(form.dataset.found, candidates.length) : form.dataset.none;
      const again = Array.from(results.querySelectorAll("input:enabled")).find((choice) => choice.value === chosen);
      if (again) {
        again.checked = true;
        submit.disabled = false;
      }
    } catch (err) {
      if (request.signal.aborted) { return; }
      console.error("Failed to find records to link", err);
      results.replaceChildren();
      status.textContent = form.dataset.failed;
    }
  };

  onSettledInput(input, () => { void search(); }, signal);
  // a search and a choice are no edits that closing the dialog would lose
  form.addEventListener("input", (event) => event.stopPropagation(), { signal });
  form.addEventListener("change", (event) => {
    event.stopPropagation();
    if (event.target.name === "itemId") { submit.disabled = false; }
  }, { signal });
  signal.addEventListener("abort", () => running?.abort(), { once: true });
  onModalOpen(dialog.id, () => {
    input.value = "";
    void search();
  }, { signal });
  // the page came back because the server refused the record: it is found and chosen again
  if (dialog.dataset.openOnLoad === "true") { void search(input.value); }
}

/** Shows the current tab of a row of tabs that is wider than the page ([data-tab-row]). */
export function connectTabRow(row) {
  const current = row.querySelector('[aria-current="page"]');
  if (!current) { return; }
  const tab = current.getBoundingClientRect();
  const visible = row.getBoundingClientRect();
  if (tab.right > visible.right) { row.scrollLeft += tab.right - visible.right; }
}

/** The milestone choices of a filter follow its project (select[data-milestone-source]); a failed request says so there. */
export function connectMilestoneFilter(source, signal) {
  const select = source.form?.querySelector("select[data-options-url]");
  if (!select) { return; }
  const milestoneNames = async (project, request) => {
    const url = new URL(select.dataset.optionsUrl, window.location.href);
    url.searchParams.set("project", project);
    const response = await fetch(url, { cache: "no-store", headers: { Accept: "application/json" }, signal: request });
    if (!response.ok) { throw new Error("Milestone choices request failed"); }
    return response.json();
  };
  let running = null;
  signal.addEventListener("abort", () => running?.abort(), { once: true });
  source.addEventListener("change", async () => {
    running?.abort();
    const request = running = new AbortController();
    const placeholder = new Option(source.value ? select.dataset.any : select.dataset.unscoped, "");
    select.replaceChildren(placeholder);
    select.disabled = true;
    if (!source.value) { return; }
    try {
      const names = await milestoneNames(source.value, request.signal);
      if (request.signal.aborted) { return; }
      select.append(...names.map((name) => new Option(name, name)));
      select.disabled = false;
    } catch (err) {
      if (request.signal.aborted) { return; }
      console.error("Failed to load milestone options", err);
      // the page states the sentence in its language (data-load-error); without it the failure is still said
      placeholder.text = select.dataset.loadError || "Could not load the milestones.";
    }
  }, { signal });
}

const DRAFT_SKIPPED = new Set(["project", "operationKey", "_csrf", "milestoneIds"]);

const isTickable = (field) => field instanceof HTMLInputElement && ["checkbox", "radio"].includes(field.type);

/** The fields of {@code form} that a draft keeps, by name: several fields of one name are one list of values. */
function draftFields(form) {
  const kept = [...form.elements].filter((field) => field.matches("input:not([type=file]), select, textarea")
    && field.name && !DRAFT_SKIPPED.has(field.name));
  return Map.groupBy(kept, (field) => field.name);
}

function restoreDraft(form, draftKey) {
  let saved;
  try {
    saved = window.sessionStorage.getItem(draftKey);
    if (!saved) { return; }
    window.sessionStorage.removeItem(draftKey);
  } catch (err) {
    // a storage the browser refuses is no fault: there is no draft then
    if (err instanceof DOMException && err.name === "SecurityError") { return; }
    throw err;
  }
  // a draft that cannot be read is dropped (the failure is logged)
  const draft = parseJsonObject(saved, "a form draft");
  if (!draft.ok) { return; }
  draftFields(form).forEach((fields, name) => {
    const values = draft.value[name];
    if (!Array.isArray(values)) { return; }
    fields.forEach((field, i) => {
      const before = isTickable(field) ? field.checked : field.value;
      // a box takes the tick it had; a choice list always has a value (its first option), so it takes the saved choice
      // whenever that option is still there; a typed field takes the saved text only when the new page left it empty
      if (isTickable(field)) {
        field.checked = values.includes(field.value);
      } else if (field instanceof HTMLSelectElement) {
        if ([...field.options].some((option) => option.value === values[i])) { field.value = values[i]; }
      } else if (!field.value) {
        field.value = values[i] ?? "";
      }
      // what follows the field (the number of the chosen tags) follows it here too
      if ((isTickable(field) ? field.checked : field.value) !== before) {
        field.dispatchEvent(new Event("change", { bubbles: true }));
      }
    });
  });
}

function saveDraft(form, draftKey) {
  const snapshot = {};
  draftFields(form).forEach((fields, name) => {
    snapshot[name] = fields.filter((field) => !isTickable(field) || field.checked).map((field) => field.value);
  });
  try {
    window.sessionStorage.setItem(draftKey, JSON.stringify(snapshot));
  } catch (err) {
    if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
      console.warn("Could not preserve form draft across project switch", err);
    }
  }
}

/**
 * The project of a form (select[data-project-reload]): switching it reloads the page for that project, with the typed values
 * of a write form kept.
 */
export function connectProjectReload(select, signal) {
  const form = select.closest("form");
  const isFilterForm = Boolean(form && form.classList.contains("list-filters"));
  const draftKey = "veridger:draft:" + window.location.pathname;
  if (!isFilterForm && form) { restoreDraft(form, draftKey); }
  select.addEventListener("change", () => {
    if (isFilterForm && form) {
      const ms = form.querySelector('select[name="milestoneId"]:not([data-milestone-source])');
      if (ms) { ms.value = ""; }
    }
  }, { signal });
  const triggerBtn = form ? form.querySelector("[data-project-reload-trigger]") : null;
  if (!triggerBtn) { return; }
  triggerBtn.addEventListener("click", () => {
    const target = select.dataset.projectReload;
    if (!target || !select.value) { return; }
    const url = addressOf(target);
    if (url?.origin !== window.location.origin) { return; }
    if (!isFilterForm && form) { saveDraft(form, draftKey); }
    url.searchParams.set("project", select.value);
    window.location.assign(url.toString());
  }, { signal });
}
