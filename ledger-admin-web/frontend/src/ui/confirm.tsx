// SPDX-License-Identifier: AGPL-3.0-or-later
import { AlertDialog } from "@base-ui/react/alert-dialog";
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useTrouble } from "@/lib/trouble";
import type { Refusal } from "@/lib/types";
import { StepUp, type StepUpState } from "@/records/reauth";
import { Button } from "./button";
import { DialogForms, keepFocus } from "./dialog-state";
import { useLeaveGuard } from "./leave-guard";
import { Lock } from "./lock";
import { claimRefusal, RefusalNotice } from "./refusal";

export interface Question {
  title: string;
  body: ReactNode;
  /** What the button says: the action itself, never "OK". */
  submit: string;
  /** The form that it sends when it is confirmed. */
  action: string;
  fields?: Record<string, string | string[]>;
  /** The action can be taken back, so its button does not warn. */
  harmless?: boolean;
  /** The person confirms the sign-in once more before it. */
  sensitive?: boolean;
  onDone?: () => void;
}

export type Ask = (question: Question) => void;

/** Asks before something that cannot be taken back, and then sends its form. */
export function useConfirm(): { ask: Ask; dialog: ReactNode } {
  const [question, setQuestion] = useState<Question | null>(null);
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [sent, setSent] = useState(false);
  const { formErrorDetail, stepUpVerified } = useProps<Refusal & StepUpState>();
  const trouble = useTrouble();
  const refusal = trouble?.write ? t(trouble.key) : formErrorDetail;
  const locked = question?.sensitive === true && !stepUpVerified;
  // the confirmation of the sign-in is a form inside the question, so the question guards what is typed there as every dialog does
  const { guard, question: leaving } = useLeaveGuard(() => setOpen(false));
  const send = () => {
    if (!question) return;
    router.post(question.action, question.fields ?? {}, {
      preserveScroll: true,
      preserveState: true,
      onStart: () => setBusy(true),
      onSuccess: (page) => {
        if ((page.props as Refusal).formErrorDetail) return;
        setOpen(false);
        question.onDone?.();
      },
      onFinish: () => {
        setBusy(false);
        setSent(true);
      },
    });
    claimRefusal();
  };
  return {
    ask: (next) => {
      setQuestion(next);
      setSent(false);
      setOpen(true);
    },
    dialog: (
      <AlertDialog.Root open={open} onOpenChange={(next) => !next && !busy && guard.leave()} onOpenChangeComplete={keepFocus}>
        <AlertDialog.Portal>
          <AlertDialog.Backdrop className="fixed inset-0 z-40 bg-black/40 transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0" />
          <AlertDialog.Popup
            aria-modal="true"
            className="fixed top-1/2 left-1/2 z-50 w-[calc(100vw-32px)] max-w-110 -translate-x-1/2 -translate-y-1/2 space-y-3 rounded-lg bg-surface p-5 shadow-pop transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0"
          >
            <AlertDialog.Title className="text-md font-semibold">{question?.title}</AlertDialog.Title>
            <AlertDialog.Description render={<div />} className="text-muted">
              {question?.body}
            </AlertDialog.Description>
            <DialogForms value={guard}>{locked && <StepUp asked />}</DialogForms>
            {sent && refusal && <RefusalNotice detail={refusal} />}
            <div className="flex flex-wrap justify-end gap-2 pt-2">
              <AlertDialog.Close disabled={busy} render={<Button>{t("common.cancel")}</Button>} />
              {!locked && (
                <Lock className="contents">
                  <Button look={question?.harmless ? "primary" : "danger"} onClick={send} disabled={busy} aria-busy={busy}>
                    {question?.submit}
                  </Button>
                </Lock>
              )}
            </div>
            {leaving}
          </AlertDialog.Popup>
        </AlertDialog.Portal>
      </AlertDialog.Root>
    ),
  };
}
