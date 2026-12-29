// SPDX-License-Identifier: AGPL-3.0-or-later
// What several tabs of the OAuth page share.
import { ChevronLeft } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import type { Paging } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import { Code } from "@/ui/text";

/** A list whose cursor ran past its last row still needs the way back. */
export function ListPager({ paging, total, shown, sizes }: { paging: Paging; total?: number; shown: number; sizes: number[] }) {
  const { Pager } = useKit();
  if (shown === 0 && paging.previousHref) {
    return (
      <ButtonLink href={paging.previousHref} icon={<ChevronLeft />}>
        {t("paging.previous")}
      </ButtonLink>
    );
  }
  return <Pager paging={paging} total={total} shown={shown} sizes={sizes} />;
}

/** Everything about one row, for what a narrow list leaves out. */
export function useDetails<T>(title: (row: T) => string, facts: (row: T) => ([string, ReactNode] | false | null)[]) {
  const [row, setRow] = useState<T | null>(null);
  return {
    open: (next: T) => setRow(() => next),
    dialog: (
      <Dialog open={row !== null} onClose={() => setRow(null)} title={row === null ? "" : title(row)} side>
        {row !== null && <Facts items={facts(row)} />}
      </Dialog>
    ),
  };
}

/** A removal that asks for the exact name first. */
export function TypedConfirm({
  action,
  hidden,
  field,
  label,
  expected,
  save,
  onClose,
}: {
  action: string;
  hidden: Record<string, string>;
  field: string;
  label: string;
  expected: string;
  save: string;
  onClose: () => void;
}) {
  const form = usePageForm(action, { [field]: "" }, { hidden, onSaved: onClose });
  const typed = String(form.data[field] ?? "").trim();
  return (
    <Form
      form={{ ...form, refusal: form.error(field) ?? form.refusal }}
      save={save}
      look="danger"
      blocked={typed === "" || typed !== expected.trim()}
      extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}
    >
      <Field
        label={label}
        error={form.error(field)}
        hint={
          <>
            {t("grants.confirm.typeNameHint")} <Code>{expected}</Code>
          </>
        }
      >
        {(control) => <Input {...control} {...form.bind(field)} required onKeyDown={(event) => event.key === "Enter" && event.nativeEvent.isComposing && event.preventDefault()} />}
      </Field>
    </Form>
  );
}
