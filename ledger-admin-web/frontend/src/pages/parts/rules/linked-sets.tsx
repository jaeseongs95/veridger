// SPDX-License-Identifier: AGPL-3.0-or-later
// The shared sets that a project follows besides the ones of every project.
import { ArrowDown, ArrowUp } from "lucide-react";
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Field, FieldGroup, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Code, TextLink } from "@/ui/text";
import { type Space } from "./types";

interface Props {
  linkedSets: { setCode: string; name: string; sortOrder: number }[];
  availableSharedSets: { setCode: string; name: string }[];
  setOrderForm: { orderedCodes: string; shown: string };
  linkSetForm?: { setCode: string; sortOrder: number | null };
  linkSetKey: string;
}

function LinkForm({ space, onSaved }: { space: Space; onSaved: () => void }) {
  const { availableSharedSets, linkSetForm, linkSetKey } = useProps<Props>();
  const form = usePageForm(
    `${space.path}/sets/link`,
    { setCode: linkSetForm?.setCode ?? availableSharedSets[0]?.setCode ?? "", sortOrder: String(linkSetForm?.sortOrder ?? "") },
    { onSaved, hidden: { operationKey: linkSetKey } },
  );
  return (
    <Form form={form} save={t("rules.linkedSets.linkBtn")}>
      <Field label={t("rules.linkedSets.setField")} error={form.error("setCode")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("setCode")}
            required
            options={availableSharedSets.map((set) => ({ value: set.setCode, label: `${set.setCode} — ${set.name}` }))}
          />
        )}
      </Field>
      <Field label={t("rules.field.sortOrder")} error={form.error("sortOrder")} optional>
        {(control) => <Input {...control} {...form.bind("sortOrder")} type="number" inputMode="numeric" min={0} max={999999} />}
      </Field>
    </Form>
  );
}

function OrderForm({ space, onSaved }: { space: Space; onSaved: () => void }) {
  const { setOrderForm, linkedSets } = useProps<Props>();
  const form = usePageForm(
    `${space.path}/sets/reorder`,
    { orderedCodes: setOrderForm.orderedCodes },
    { onSaved, hidden: { shown: setOrderForm.shown } },
  );
  const codes = form.data.orderedCodes.split(",").filter(Boolean);
  const move = (from: number, to: number) => {
    const next = [...codes];
    next.splice(to, 0, ...next.splice(from, 1));
    form.set("orderedCodes", next.join(","));
  };
  return (
    <Form form={form} save={t("rules.linkedSets.reorderBtn")}>
      <FieldGroup className="[&>legend]:sr-only" legend={t("rules.linkedSets.title")} error={form.error("orderedCodes")}>
        <ol className="divide-y rounded-lg border">
          {codes.map((code, index) => (
            <li key={code} className="flex items-center gap-2 py-1 pr-1 pl-3">
              <span className="min-w-0 flex-1 truncate">{linkedSets.find((set) => set.setCode === code)?.name ?? code}</span>
              <Button
                look="ghost"
                label={t("rules.linkedSets.up", code)}
                icon={<ArrowUp />}
                disabled={index === 0}
                onClick={() => move(index, index - 1)}
              />
              <Button
                look="ghost"
                label={t("rules.linkedSets.down", code)}
                icon={<ArrowDown />}
                disabled={index === codes.length - 1}
                onClick={() => move(index, index + 1)}
              />
            </li>
          ))}
        </ol>
      </FieldGroup>
    </Form>
  );
}

export function LinkedSets({ space }: { space: Space }) {
  const { linkedSets, availableSharedSets, linkSetForm } = useProps<Props>();
  const [dialog, setDialog] = useState<"link" | "order" | null>(linkSetForm ? "link" : null);
  const close = () => setDialog(null);
  const { ask, dialog: question } = useConfirm();
  const unlink = (setCode: string) =>
    ask({
      title: t("rules.linkedSets.unlinkTitle"),
      body: t("rules.linkedSets.unlinkConfirm", setCode),
      submit: t("rules.linkedSets.unlink"),
      action: `${space.path}/sets/unlink`,
      fields: { setCode },
    });
  const { shown, more } = useFew(linkedSets, 10);
  return (
    <Section
      // the tab above names the list and counts it
      quiet
      title={t("rules.linkedSets.title")}
      count={linkedSets.length}
      actions={
        <>
          {linkedSets.length > 1 && <Button onClick={() => setDialog("order")}>{t("rules.linkedSets.reorderOpen")}</Button>}
          {availableSharedSets.length > 0 && <Button onClick={() => setDialog("link")}>{t("rules.linkedSets.linkBtn")}</Button>}
        </>
      }
    >
      {linkedSets.length === 0 ? (
        <p className="text-muted">{t("rules.linkedSets.empty")}</p>
      ) : (
        <ul className="divide-y rounded-lg border bg-surface">
          {shown.map((set) => (
            <li key={set.setCode} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-4 py-2">
              <TextLink href={`/rule-sets/${encodeURIComponent(set.setCode)}`}>
                <Code>{set.setCode}</Code>
              </TextLink>
              <span className="min-w-0 flex-1 basis-32 break-words">{set.name}</span>
              <span className="text-sm text-muted">{t("rules.linkedSets.order", set.sortOrder)}</span>
              <Button look="ghost" aria-label={`${t("rules.linkedSets.unlink")}: ${set.setCode}`} onClick={() => unlink(set.setCode)}>
                {t("rules.linkedSets.unlink")}
              </Button>
            </li>
          ))}
        </ul>
      )}
      {more}
      <Dialog open={dialog === "link"} onClose={close} title={t("rules.linkedSets.choose")}>
        <LinkForm space={space} onSaved={close} />
      </Dialog>
      <Dialog open={dialog === "order"} onClose={close} title={t("rules.linkedSets.reorderOpen")}>
        <OrderForm space={space} onSaved={close} />
      </Dialog>
      {question}
    </Section>
  );
}
