// SPDX-License-Identifier: AGPL-3.0-or-later
// What keeps a dialog from closing over its forms, for every dialog that holds one.
import { AlertDialog } from "@base-ui/react/alert-dialog";
import { type ReactNode, useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "./button";
import type { DialogState, FormState } from "./dialog-state";

/**
 * `guard` is what the forms of the dialog are given (`DialogForms`), and its `leave` is every way out of the dialog: it stays
 * while a form is being sent, and over input that was not saved it asks first. `question` stands inside the popup of the
 * dialog. Without `then`, leaving is `close`.
 */
export function useLeaveGuard(close: () => void): { guard: DialogState; question: ReactNode } {
  const [forms] = useState(() => new Map<string, FormState>());
  const [asking, setAsking] = useState(false);
  const next = useRef(close);
  const leave = (then: () => void = close) => {
    next.current = then;
    const states = [...forms.values()];
    if (states.some((form) => form.busy)) return;
    if (states.some((form) => form.changed)) setAsking(true);
    else then();
  };
  const question = (
    <AlertDialog.Root open={asking} onOpenChange={setAsking}>
      <AlertDialog.Portal>
        <AlertDialog.Popup aria-modal="true" className="fixed top-1/2 left-1/2 z-60 w-[calc(100vw-32px)] max-w-100 -translate-x-1/2 -translate-y-1/2 space-y-4 rounded-lg border bg-surface p-5 shadow-pop">
          <AlertDialog.Title className="font-medium">{t("modal.dirtyMessage")}</AlertDialog.Title>
          <div className="flex flex-wrap justify-end gap-2">
            <AlertDialog.Close render={<Button>{t("modal.dirtyKeep")}</Button>} />
            <Button
              look="danger"
              onClick={() => {
                setAsking(false);
                next.current();
              }}
            >
              {t("modal.dirtyDiscard")}
            </Button>
          </div>
        </AlertDialog.Popup>
      </AlertDialog.Portal>
    </AlertDialog.Root>
  );
  return { guard: { forms, leave }, question };
}
