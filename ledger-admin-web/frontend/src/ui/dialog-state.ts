// SPDX-License-Identifier: AGPL-3.0-or-later
// What the forms of a dialog tell it, so that it does not close over them.
import { createContext, useContext, useEffect, useId } from "react";

export interface FormState {
  /** It holds input that was not saved. */
  changed: boolean;
  /** It is being sent. */
  busy: boolean;
}

interface DialogState {
  forms: Map<string, FormState>;
  /** Closes the dialog, or does `then` in its place; over input that was not saved it asks first. */
  leave: (then?: () => void) => void;
}

export const DialogForms = createContext<DialogState | null>(null);

/** The button that opened a dialog can be gone after its work, with its row: then the focus goes to the content, not to nowhere. */
export function keepFocus(open: boolean): void {
  if (open) return;
  // the dialog gives the focus back in the next frame
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      // one that was opened since then looks after the focus itself, also while it closes
      if (document.querySelector("[role=dialog], [role=alertdialog]")) return;
      if (document.activeElement === document.body) document.getElementById("main")?.focus({ preventScroll: true });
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
  useEffect(() => {
    forms?.set(id, { changed, busy });
    return () => {
      forms?.delete(id);
    };
  }, [forms, id, changed, busy]);
}
