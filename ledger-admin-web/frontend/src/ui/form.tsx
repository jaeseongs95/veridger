// SPDX-License-Identifier: AGPL-3.0-or-later
import { AlertDialog } from "@base-ui/react/alert-dialog";
import { useForm } from "@inertiajs/react";
import { type ReactNode, type SubmitEvent, createContext, useContext, useEffect, useId, useRef, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { usePageState } from "@/lib/page-state";
import { useTrouble } from "@/lib/trouble";
import type { Refusal } from "@/lib/types";
import { holdComposingEnter } from "@/lib/ime";
import { Button, type Look } from "./button";
import { cx } from "./cx";
import { DialogFooter } from "./dialog-footer";
import { DialogForms, type FormState, useDialogForm } from "./dialog-state";
import { Lock } from "./lock";
import { claimRefusal, RefusalNotice } from "./refusal";

type Data = Record<string, string | number | boolean | string[] | null>;

interface Options<T extends Data> {
  /** Runs after the form was saved, for example to close its dialog. */
  onSaved?: (props: Record<string, unknown>) => void;
  /** Changes what is sent, for example to add the button that was pressed. */
  send?: (data: T) => Data;
  /**
   * Fields that the person does not see. They are read when the form is sent, so a page that was shown again gives its new ones,
   * except those that say which version was seen: they stay as they were when the form was filled, until a write succeeds.
   */
  hidden?: Data;
  /** The page shows the refusal of another form of it, so this one stays quiet. */
  quiet?: boolean;
  /** The form holds input beside its fields, such as a choice that is kept in a state of its own, that differs from the start. */
  edited?: boolean;
}

/** Says which state of a record the form was filled from: `version`, `expected…` and `shown…`. */
const saysWhatWasSeen = (name: string) => name === "version" || name.startsWith("expected") || name.startsWith("shown");

const seenIn = (hidden: Data = {}): Data => Object.fromEntries(Object.entries(hidden).filter(([name]) => saysWhatWasSeen(name)));

/**
 * A form of a page. It posts to `action` as the browser would, keeps what was typed when the server refuses it, marks the
 * inputs that the server names, and moves the focus to the first of them.
 */
export function usePageForm<T extends Data>(action: string, initial: T, { onSaved, send, hidden, quiet, edited }: Options<T> = {}) {
  const form = useForm<Data>(initial);
  const page = useProps<Refusal>();
  const element = useRef<HTMLFormElement>(null);
  // a refusal belongs to the form that was sent, not to every form of the page
  const sent = useRef(false);
  // read with the first values of the fields, and anew after a write of this document, never because a page was fetched again
  const { written } = usePageState();
  const [seen, setSeen] = useState(() => ({ at: written, values: seenIn(hidden) }));
  if (seen.at !== written) setSeen({ at: written, values: seenIn(hidden) });
  const refused = sent.current && !quiet;
  const trouble = useTrouble();
  // a request that failed says nothing about the fields
  const lost = sent.current && trouble?.write ? t(trouble.key) : undefined;
  const refusal = lost ?? (refused ? (page.formErrorDetail ?? undefined) : undefined);
  const put = (changed: Data) => form.setData((present) => ({ ...present, ...changed }));
  const submit = (event?: SubmitEvent) => {
    event?.preventDefault();
    sent.current = true;
    form.transform((data) => ({ ...hidden, ...seen.values, ...(send ? send(data as T) : data) }));
    form.post(action, {
      preserveScroll: true,
      preserveState: true,
      onSuccess: (next) => {
        if ((next.props as Refusal).formErrorDetail) return;
        sent.current = false;
        onSaved?.(next.props as unknown as Record<string, unknown>);
      },
    });
    claimRefusal();
  };
  const told = refusal ?? (sent.current ? page.formErrorDetail : undefined);
  useEffect(() => {
    if (told) (element.current?.querySelector<HTMLElement>('[aria-invalid="true"]') ?? element.current?.querySelector<HTMLElement>("[data-refusal]"))?.focus();
  }, [told, page.fieldErrors]);
  return {
    data: form.data as T,
    set: <K extends keyof T & string>(name: K, value: T[K]) => put({ [name]: value }),
    /** Changes several fields at once. */
    setAll: (changed: Partial<T>) => put(changed as Data),
    /** The properties of a text input, a select or a text area for the field `name`. */
    bind: <K extends keyof T & string>(name: K) => ({
      name,
      value: String(form.data[name] ?? ""),
      onChange: (event: { target: { value: string } }) => put({ [name]: event.target.value }),
    }),
    /** The properties of a checkbox for the field `name`. */
    check: <K extends keyof T & string>(name: K) => ({
      name,
      checked: form.data[name] === true,
      onChange: (event: { target: { checked: boolean } }) => put({ [name]: event.target.checked }),
    }),
    error: (name: string): string | undefined => (refused ? page.fieldErrors?.[name] : undefined),
    refusal,
    outdated: !!lost || (refused && page.formOutdated === true),
    busy: form.processing,
    changed: form.isDirty || !!edited,
    submit,
    element,
  };
}

type PageForm = Pick<ReturnType<typeof usePageForm>, "submit" | "element" | "refusal" | "outdated" | "busy" | "changed">;

/** What the form around a button holds, for a way back that leaves only that form. */
const Around = createContext<FormState>({ changed: false, busy: false });

/**
 * The way back from a form, asking first when something typed would be lost, and shut while the form is being sent. Without `then` it
 * closes the dialog that holds the form, and is nothing outside a dialog. With `then` it leaves only this form, for a dialog or a page
 * that stays; what other forms there hold is not lost and is not asked about.
 */
export function LeaveButton({ then }: { then?: () => void }) {
  const dialog = useContext(DialogForms);
  const form = useContext(Around);
  const [asking, setAsking] = useState(false);
  if (!then) {
    return (
      dialog && (
        <Button onClick={() => dialog.leave()} disabled={form.busy}>
          {t("common.cancel")}
        </Button>
      )
    );
  }
  return (
    <>
      <Button onClick={() => (form.changed ? setAsking(true) : then())} disabled={form.busy}>
        {t("common.cancel")}
      </Button>
      <AlertDialog.Root open={asking} onOpenChange={setAsking}>
        <AlertDialog.Portal>
          <AlertDialog.Backdrop className="fixed inset-0 z-50 bg-black/40" />
          <AlertDialog.Popup aria-modal="true" className="fixed top-1/2 left-1/2 z-60 w-[calc(100vw-32px)] max-w-100 -translate-x-1/2 -translate-y-1/2 space-y-4 rounded-lg border bg-surface p-5 shadow-pop">
            <AlertDialog.Title className="font-medium">{t("modal.dirtyMessage")}</AlertDialog.Title>
            <div className="flex flex-wrap justify-end gap-2">
              <AlertDialog.Close render={<Button>{t("modal.dirtyKeep")}</Button>} />
              <Button
                look="danger"
                onClick={() => {
                  setAsking(false);
                  then();
                }}
              >
                {t("modal.dirtyDiscard")}
              </Button>
            </div>
          </AlertDialog.Popup>
        </AlertDialog.Portal>
      </AlertDialog.Root>
    </>
  );
}

/** The form element with its refusal above the fields and its actions below them. */
export function Form({
  form,
  children,
  save,
  look = "primary",
  extra,
  className,
  blocked,
}: {
  form: PageForm;
  children?: ReactNode;
  /** The text of the button that sends the form. */
  save: string;
  look?: Look;
  /** More buttons after the first. */
  extra?: ReactNode;
  className?: string;
  /** The form cannot be sent yet. */
  blocked?: boolean;
}) {
  // what was refused is not saved, even when it is what the page began with
  const state = { changed: form.changed || !!form.refusal, busy: form.busy };
  useDialogForm(state.changed, state.busy);
  // the actions of a dialog are drawn outside of the form, so its button names the form that it sends
  const id = useId();
  // in a dialog the way back stands beside the way forward
  const others = extra ?? <LeaveButton />;
  return (
    <Around value={state}>
      <form id={id} ref={form.element} onSubmit={form.submit} onKeyDown={holdComposingEnter} noValidate className={cx("grid max-w-160 gap-5", className)}>
        {form.refusal && <RefusalNotice detail={form.refusal} outdated={form.outdated} />}
        <Lock className="contents">{children}</Lock>
        {/* as in every question, the way back comes first and the way forward last */}
        <DialogFooter>
          {others && (
            <span data-extra="" data-way-out={look === "danger" || undefined} className="contents">
              {others}
            </span>
          )}
          <Lock className="contents">
            <Button type="submit" form={id} look={look} disabled={form.busy || blocked} aria-busy={form.busy}>
              {save}
            </Button>
          </Lock>
        </DialogFooter>
      </form>
    </Around>
  );
}
