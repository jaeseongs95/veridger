// SPDX-License-Identifier: AGPL-3.0-or-later
import { Upload } from "lucide-react";
import { useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { useConfirm } from "@/ui/confirm";
import { cx } from "@/ui/cx";
import { Field, Textarea } from "@/ui/field";
import { Form, LeaveButton, usePageForm } from "@/ui/form";

interface Props {
  initial: { guidelines: string; version: number };
  maxLength: number;
  onClose: () => void;
}

export function GuidelinesForm({ initial, maxLength, onClose }: Props) {
  // the version is the one of the latest page, so a text saved by someone else is refused
  const form = usePageForm("/reviews/guidelines", { guidelines: initial.guidelines }, { onSaved: onClose, hidden: { version: initial.version } });
  const [fileError, setFileError] = useState<string>();
  // the question below sends the version that the text was written over, as the form does
  const [version] = useState(initial.version);
  const box = useRef<HTMLTextAreaElement>(null);
  const { ask, dialog } = useConfirm();
  const { sheet } = useKit();
  // saving an empty box removes the guidelines, which is asked about first
  const submit: typeof form.submit = (event) => {
    if (!initial.guidelines.trim() || form.data.guidelines.trim()) return form.submit(event);
    event?.preventDefault();
    ask({
      title: t("reviewGuidelines.clear.title"),
      body: t("reviewGuidelines.clear.body"),
      submit: t("reviewGuidelines.clear.submit"),
      action: "/reviews/guidelines",
      fields: { guidelines: form.data.guidelines, version: String(version) },
      onDone: onClose,
    });
  };
  const take = async (input: HTMLInputElement) => {
    setFileError(undefined);
    const file = input.files?.[0];
    if (!file) return;
    const refuse = (message: string) => {
      input.value = "";
      setFileError(message);
      input.focus();
    };
    // a character that is counted takes at most 3 bytes, and a byte order mark 3 more: a larger file is not read at all
    if (file.size > maxLength * 3 + 3) return refuse(t("reviewGuidelines.file.tooLong", maxLength));
    let bytes: ArrayBuffer;
    try {
      bytes = await file.arrayBuffer();
    } catch (failure) {
      // such as a file that was moved or may not be read
      console.error("the chosen file could not be read", failure);
      return refuse(t("reviewGuidelines.file.unreadable"));
    }
    input.value = "";
    let text: string;
    try {
      text = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    } catch (notUtf8) {
      if (!(notUtf8 instanceof TypeError)) throw notUtf8;
      return refuse(t("reviewGuidelines.file.notUtf8"));
    }
    // a text box holds and counts a line break as one LF, whatever the file wrote
    text = text.replace(/\r\n?/g, "\n");
    if (text.length > maxLength) {
      return refuse(t("reviewGuidelines.file.tooLong", maxLength));
    }
    form.set("guidelines", text);
    box.current?.focus();
  };
  return (
    <>
      <Form
        form={{ ...form, submit }}
        save={t("reviewGuidelines.save")}
        extra={<LeaveButton then={onClose} />}
        // the buttons stay in sight below a long text; a phone has its bar of pages at the bottom
        className={cx(
          "max-w-240 [&>div:last-child]:sticky [&>div:last-child]:z-10 [&>div:last-child]:bg-canvas [&>div:last-child]:py-2",
          sheet ? "[&>div:last-child]:bottom-[calc(56px+env(safe-area-inset-bottom))] max-[11.25em]:[&>div:last-child]:bottom-0" : "[&>div:last-child]:bottom-0",
        )}
      >
        <Field label={t("reviewGuidelines.file")} hint={t("reviewGuidelines.file.help")} error={fileError}>
          {/* the field of the browser says "choose file" in its own words and look; the input keeps the focus and a button of the product stands for it */}
          {(control) => (
            <div>
              <input {...control} type="file" accept=".md,.markdown,.txt,text/markdown,text/plain" onChange={(event) => void take(event.target)} className="peer sr-only" />
              <label
                htmlFor={control.id}
                className="inline-flex h-8 items-center gap-2 rounded-md border bg-surface px-3 text-sm font-medium hover:bg-hover peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-accent touch:h-11 touch:text-base"
              >
                <Upload aria-hidden="true" className="size-4" />
                {t("reviewGuidelines.file.choose")}
              </label>
            </div>
          )}
        </Field>
        <Field label={t("reviewGuidelines.text")} hint={t("reviewGuidelines.help", maxLength)} error={form.error("guidelines")}>
          {(control) => <Textarea {...control} {...form.bind("guidelines")} ref={box} rows={12} maxLength={maxLength} spellCheck={false} className="min-h-[55dvh] font-mono" />}
        </Field>
      </Form>
      {dialog}
    </>
  );
}
