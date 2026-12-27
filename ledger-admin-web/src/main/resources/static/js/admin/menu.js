// SPDX-License-Identifier: AGPL-3.0-or-later

// The menus of actions ([popover][role="menu"]) that a button of the page opens ([popovertarget]). The browser opens and closes
// them and gives the focus back to the button; this places a menu at its button and moves the focus with the arrow keys.

const MENU = '[popover][role="menu"]';

/** The button that opens the menu that {@code element} is in, or null when it is in none. */
export function menuButtonOf(element) {
  const menu = element?.closest?.(MENU);
  return menu ? document.querySelector(`[popovertarget="${CSS.escape(menu.id)}"]`) : null;
}

const itemsOf = (menu) => Array.from(menu.querySelectorAll('[role="menuitem"]:not(:disabled)'))
  .filter((item) => item.checkVisibility({ visibilityProperty: true }));

/**
 * Puts a menu below its button, on the side of the page where there is more room; above it where the page ends and there is more
 * room above. A menu that is higher than its room gets the height of the room and scrolls.
 */
function place(menu, button) {
  const at = button.getBoundingClientRect();
  const width = document.documentElement.clientWidth;
  const toTheLeft = at.left + at.right > width;
  menu.style.left = toTheLeft ? "auto" : `${at.left}px`;
  menu.style.right = toTheLeft ? `${width - at.right}px` : "auto";
  menu.style.maxHeight = "";
  const below = window.innerHeight - at.bottom;
  const above = menu.offsetHeight > below && at.top > below;
  menu.style.top = above ? "auto" : `${at.bottom}px`;
  menu.style.bottom = above ? `${window.innerHeight - at.top}px` : "auto";
  menu.style.maxHeight = `${above ? at.top : below}px`;
}

function closeMenus() {
  document.querySelectorAll(`${MENU}:popover-open`).forEach((menu) => menu.hidePopover());
}

function moveFocus(event, menu) {
  const items = itemsOf(menu);
  const at = items.indexOf(document.activeElement);
  const to = { ArrowDown: at + 1, ArrowUp: at < 0 ? -1 : at - 1, Home: 0, End: -1 }[event.key];
  if (to === undefined || items.length === 0) { return; }
  event.preventDefault();
  items.at(to % items.length).focus();
}

/** Connects the menus of the page; a browser without popovers shows their entries in the page, and there is nothing to open. */
export function connectMenus(signal) {
  if (typeof HTMLElement.prototype.showPopover !== "function") { return; }
  // these two events do not bubble
  const onToggle = (name, handler) => document.addEventListener(name, (event) => {
    if (!(event.target instanceof Element) || !event.target.matches(MENU)) { return; }
    const button = document.querySelector(`[popovertarget="${CSS.escape(event.target.id)}"]`);
    if (button) { handler(event.target, button, event.newState === "open"); }
  }, { capture: true, signal });
  onToggle("beforetoggle", (menu, button, open) => {
    button.setAttribute("aria-expanded", String(open));
    if (open) { place(menu, button); }
  });
  onToggle("toggle", (menu, button, open) => {
    if (!open) { return; }
    place(menu, button);
    itemsOf(menu)[0]?.focus({ preventScroll: true });
  });

  document.addEventListener("keydown", (event) => {
    if (!(event.target instanceof Element)) { return; }
    const menu = event.target.closest(MENU);
    if (menu && event.key === "Tab") {
      // the focus goes on from the button, as if the menu had not been there
      menuButtonOf(menu)?.focus();
      menu.hidePopover();
    } else if (menu) {
      moveFocus(event, menu);
    } else if (event.key === "ArrowDown" && event.target.matches('[popovertarget][aria-haspopup="menu"]')) {
      event.preventDefault();
      document.getElementById(event.target.getAttribute("popovertarget"))?.showPopover();
    }
  }, { signal });
  document.addEventListener("click", (event) => {
    if (event.target instanceof Element && event.target.closest(`${MENU} [role="menuitem"]`)) { closeMenus(); }
  }, { signal });
  // a menu stays where it was opened, so it does not outlive a move of its button; its own entries may scroll
  document.addEventListener("scroll", (event) => {
    if (!(event.target instanceof Element && event.target.closest(MENU))) { closeMenus(); }
  }, { capture: true, passive: true, signal });
  window.addEventListener("resize", closeMenus, { signal });
}
