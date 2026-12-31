// SPDX-License-Identifier: AGPL-3.0-or-later
// What the forms of a dialog tell it, so that it does not close over them.
import { createContext, useContext, useId, useLayoutEffect } from "react";

export interface FormState {
  /** It holds input that was not saved. */
  changed: boolean;
  /** It is being sent. */
  busy: boolean;
}

export interface DialogState {
  forms: Map<string, FormState>;
  /** Closes the dialog, or does `then` in its place; over input that was not saved it asks first. */
  leave: (then?: () => void) => void;
}

export const DialogForms = createContext<DialogState | null>(null);

const FOCUSABLE = "a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]";
const SHOWN = "[role=dialog], [role=alertdialog]";

/** What had the focus last, newest at the end: what opens a dialog is among them, even when its menu has gone since. */
const focused: HTMLElement[] = [];
document.addEventListener("focusin", (event) => {
  if (!(event.target instanceof HTMLElement)) return;
  focused.push(event.target);
  if (focused.length > 20) focused.shift();
});

/**
 * Read as a dialog opens, before the focus moves into it: what opened it, then everything around that, so that the nearest of
 * them that is still there can take the focus back. An item of a menu is left out, its menu closes and its button stays.
 */
export function wayBack(dialog: Element | null | undefined): HTMLElement[] {
  const way: HTMLElement[] = [];
  let next: HTMLElement | null | undefined = [...focused]
    .reverse()
    .find((one) => one.isConnected && !one.closest("[role=menu], [role=listbox]") && !dialog?.contains(one));
  for (; next && next !== document.body; next = next.parentElement) way.push(next);
  return way;
}

/**
 * After a dialog has closed or was taken away, the focus must not be left on the page as a whole: it goes back `way` (see
 * {@link wayBack}), and to the content where nothing of that is left.
 */
export function keepFocus(open: boolean, way: HTMLElement[] = []): void {
  if (open) return;
  // the dialog gives the focus back in the next frame
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      if (document.activeElement !== document.body) return;
      // one that was opened since then looks after the focus itself, also while it closes: only a place inside an open one is taken
      const shown = document.querySelector(SHOWN);
      const back = way.find(
        (one) =>
          one.isConnected &&
          one.matches(FOCUSABLE) &&
          !one.closest("[inert], [hidden]") &&
          (!shown || one.closest(SHOWN)?.hasAttribute("data-open")),
      );
      (back ?? (shown ? null : document.getElementById("main")))?.focus({ preventScroll: true });
    }),
  );
}

/** A step inside of a dialog that takes the dialog away. */
export const useLeaveDialog = (): ((then: () => void) => void) => {
  const dialog = useContext(DialogForms);
  return (then) => (dialog ? dialog.leave(then) : then());
};

export function useDialogForm(changed: boolean, busy: boolean): void {
  const forms = useContext(DialogForms)?.forms;
  const id = useId();
  // told in the commit that draws the form: a way out that is drawn as open must not still be read as busy
  useLayoutEffect(() => {
    forms?.set(id, { changed, busy });
    return () => {
      forms?.delete(id);
    };
  }, [forms, id, changed, busy]);
}
