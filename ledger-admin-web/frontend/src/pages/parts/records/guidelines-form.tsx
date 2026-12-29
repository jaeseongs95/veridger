// SPDX-License-Identifier: AGPL-3.0-or-later
import { useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Field, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";

interface Props {
  initial: { guidelines: string; version: number };
  maxLength: number;
  onClose: () => void;
}

export function GuidelinesForm({ initial, maxLength, onClose }: Props) {
  // the version is the one of the latest page, so a text saved by someone else is refused
  const form = usePageForm("/reviews/guidelines", { guidelines: initial.guidelines }, { onSaved: onClose, hidden: { version: initial.version } });
  const [fileError, setFileError] = useState<string>();
  const box = useRef<HTMLTextAreaElement>(null);
  const take = async (input: HTMLInputElement) => {
    setFileError(undefined);
    const file = input.files?.[0];
    if (!file) return;
    const bytes = await file.arrayBuffer();
    input.value = "";
    let text: string;
    try {
      text = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    } catch (notUtf8) {
      if (!(notUtf8 instanceof TypeError)) throw notUtf8;
      setFileError(t("reviewGuidelines.file.notUtf8"));
      input.focus();
      return;
    }
    // a text box holds and counts a line break as one LF, whatever the file wrote
    text = text.replace(/\r\n?/g, "\n");
    if (text.length > maxLength) {
      setFileError(t("reviewGuidelines.file.tooLong", maxLength));
      input.focus();
      return;
    }
    form.set("guidelines", text);
    box.current?.focus();
  };
  return (
    <Form form={form} save={t("reviewGuidelines.save")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>} className="max-w-240">
      <Field label={t("reviewGuidelines.file")} hint={t("reviewGuidelines.file.help")} error={fileError}>
        {(control) => <Input {...control} type="file" accept=".md,.markdown,.txt,text/markdown,text/plain" onChange={(event) => void take(event.target)} className="h-auto! py-1.5" />}
      </Field>
      <Field label={t("reviewGuidelines.text")} hint={t("reviewGuidelines.help", maxLength)} error={form.error("guidelines")}>
        {(control) => <Textarea {...control} {...form.bind("guidelines")} ref={box} rows={24} maxLength={maxLength} spellCheck={false} className="font-mono" />}
      </Field>
    </Form>
  );
}
