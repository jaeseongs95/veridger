// SPDX-License-Identifier: AGPL-3.0-or-later
import { useForm } from "@inertiajs/react";
import { type FormEvent, type ReactNode, useEffect, useRef } from "react";
import { useProps } from "@/lib/app";
import type { Refusal } from "@/lib/types";
import { Button, type Look } from "./button";
import { cx } from "./cx";
import { claimRefusal, RefusalNotice } from "./refusal";

type Data = Record<string, string | number | boolean | string[] | null>;

interface Options<T extends Data> {
  /** Runs after the form was saved, for example to close its dialog. */
  onSaved?: () => void;
  /** Changes what is sent, for example to add the button that was pressed. */
  send?: (data: T) => Data;
  /** Fields that the person does not see. They are read when the form is sent, so a page that was shown again gives its new ones. */
  hidden?: Data;
  /** The page shows the refusal of another form of it, so this one stays quiet. */
  quiet?: boolean;
}

/**
 * A form of a page. It posts to `action` as the browser would, keeps what was typed when the server refuses it, marks the
 * inputs that the server names, and moves the focus to the first of them.
 */
export function usePageForm<T extends Data>(action: string, initial: T, { onSaved, send, hidden, quiet }: Options<T> = {}) {
  const form = useForm<Data>(initial);
  const page = useProps<Refusal>();
  const element = useRef<HTMLFormElement>(null);
  // a refusal belongs to the form that was sent, not to every form of the page
  const sent = useRef(false);
  const refused = sent.current && !quiet;
  const put = (changed: Data) => form.setData((present) => ({ ...present, ...changed }));
  const submit = (event?: FormEvent) => {
    event?.preventDefault();
    sent.current = true;
    form.transform((data) => ({ ...hidden, ...(send ? send(data as T) : data) }));
    form.post(action, {
      preserveScroll: true,
      preserveState: true,
      onSuccess: (next) => {
        if ((next.props as Refusal).formErrorDetail) return;
        sent.current = false;
        onSaved?.();
      },
    });
    claimRefusal();
  };
  useEffect(() => {
    if (refused && page.formErrorDetail) element.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus();
  }, [refused, page.formErrorDetail, page.fieldErrors]);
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
    refusal: refused ? (page.formErrorDetail ?? undefined) : undefined,
    outdated: refused && page.formOutdated === true,
    busy: form.processing,
    changed: form.isDirty,
    submit,
    element,
  };
}

type PageForm = Pick<ReturnType<typeof usePageForm>, "submit" | "element" | "refusal" | "outdated" | "busy">;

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
  return (
    <form ref={form.element} onSubmit={form.submit} noValidate className={cx("grid max-w-160 gap-5", className)}>
      {form.refusal && <RefusalNotice detail={form.refusal} outdated={form.outdated} />}
      {children}
      <div className="flex flex-wrap items-center gap-2">
        <Button type="submit" look={look} disabled={form.busy || blocked} aria-busy={form.busy}>
          {save}
        </Button>
        {extra}
      </div>
    </form>
  );
}
