// SPDX-License-Identifier: AGPL-3.0-or-later

// The long parts of a page as tabs (WAI-ARIA tabs, activated by moving to them). The server renders every panel as a normal
// section, one after another; without this script the page stays like that. To make tabs of the parts of a page:
//   <div data-tabs="name of the group (a message)">
//     <section id="stable-id" data-tab-label="label of the tab (a message)">...</section>
//     ...
//   </div>
// The panels are the children of the group that have data-tab-label and an id; what is left out by the server gives no tab. A
// fragment that replaces its host element (th:replace) goes inside an element that carries the id and the label. A dialog that
// a button outside its panel opens must stand outside the panels: nothing in a hidden panel is shown.
//
// The chosen tab is the fragment of the address (no new history entry). A fragment that names a panel, or an element inside one,
// opens that panel; a panel that holds a refused form, a form result or an alert is opened first of all.

import { elementOfHash, pageOf } from "./dom.js";

// What a panel shows the owner that they must see: a refused form, the result of a form, an alert, a dialog that opens by itself.
const NEEDS_ATTENTION = '[data-refusal], [data-form-result], [data-spa-write-error], [aria-invalid="true"], '
  + '[role="alert"]:not([hidden]), dialog[data-open-on-load="true"]';

// The tab chosen last, with the page it was chosen on: a saved change, or the next rows of a list in a tab, draw the same page
// anew with another query, and the same tab stays chosen; the page of another record has its own tabs (pageOf).
let chosen = { page: "", panel: "" };

const addressWithoutHash = () => pageOf(new URL(window.location.href));

/** Connects the tab group {@code container}. */
export function connectTabs(container, signal) {
  const panels = [...container.querySelectorAll(":scope > [data-tab-label][id]")];
  if (panels.length === 0) { return; }
  const list = document.createElement("div");
  list.className = "tab-list section-tabs";
  list.setAttribute("role", "tablist");
  list.setAttribute("aria-label", container.dataset.tabs);
  const named = panels.map((panel) => panel.getAttribute("aria-labelledby"));
  const tabs = panels.map((panel) => {
    const tab = document.createElement("button");
    tab.type = "button";
    tab.className = "tab-btn";
    tab.id = `${panel.id}-tab`;
    tab.setAttribute("role", "tab");
    tab.setAttribute("aria-controls", panel.id);
    tab.textContent = panel.dataset.tabLabel;
    panel.setAttribute("role", "tabpanel");
    panel.setAttribute("aria-labelledby", tab.id);
    panel.setAttribute("tabindex", "0");
    list.appendChild(tab);
    return tab;
  });
  panels[0].before(list);

  const select = (index) => {
    tabs.forEach((tab, at) => {
      tab.setAttribute("aria-selected", String(at === index));
      tab.tabIndex = at === index ? 0 : -1;
      panels[at].hidden = at !== index;
    });
  };
  const holding = (element) => (element ? panels.findIndex((panel) => panel.contains(element)) : -1);
  const remember = (index) => { chosen = { page: addressWithoutHash(), panel: panels[index].id }; };
  // The owner's choice: kept in the address, which the navigation is told about.
  const choose = (index) => {
    select(index);
    remember(index);
    const url = new URL(window.location.href);
    url.hash = panels[index].id;
    window.history.replaceState(window.history.state, "", url);
    document.dispatchEvent(new CustomEvent("veridger:url-replaced"));
  };
  // Opens the panel that the fragment names or holds. The browser could not jump to an element in a hidden panel.
  const followHash = () => {
    const target = elementOfHash(window.location.hash);
    const index = holding(target);
    if (index < 0) { return false; }
    select(index);
    remember(index);
    if (target !== panels[index]) { target.scrollIntoView(); }
    return true;
  };
  const openFirst = () => {
    const refused = panels.findIndex((panel) => panel.querySelector(NEEDS_ATTENTION));
    if (refused >= 0) { select(refused); return; }
    if (followHash()) { return; }
    const last = chosen.page === addressWithoutHash() ? panels.findIndex((panel) => panel.id === chosen.panel) : -1;
    select(Math.max(last, 0));
  };

  list.addEventListener("click", (event) => {
    const index = tabs.indexOf(event.target.closest('[role="tab"]'));
    if (index >= 0) { choose(index); }
  }, { signal });
  list.addEventListener("keydown", (event) => {
    const at = tabs.indexOf(event.target);
    if (at < 0 || event.altKey || event.ctrlKey || event.metaKey) { return; }
    const to = { ArrowRight: (at + 1) % tabs.length, ArrowLeft: (at + tabs.length - 1) % tabs.length,
      Home: 0, End: tabs.length - 1 }[event.key];
    if (to === undefined) { return; }
    event.preventDefault();
    choose(to);
    tabs[to].focus();
  }, { signal });
  // a form that could not be sent says so on itself: its panel is the one to show
  container.addEventListener("veridger:write-failed", (event) => {
    const index = holding(event.target);
    if (index >= 0) { select(index); }
  }, { signal });
  window.addEventListener("hashchange", followHash, { signal });
  // the navigation shows a page before it writes the address of that page
  document.addEventListener("veridger:address", openFirst, { signal });
  signal.addEventListener("abort", () => {
    list.remove();
    panels.forEach((panel, at) => {
      panel.hidden = false;
      panel.removeAttribute("role");
      panel.removeAttribute("tabindex");
      if (named[at] === null) { panel.removeAttribute("aria-labelledby"); }
      else { panel.setAttribute("aria-labelledby", named[at]); }
    });
  }, { once: true });
  openFirst();
}
