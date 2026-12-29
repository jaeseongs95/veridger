// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import type { Limits } from "@/lib/types";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty } from "@/ui/layout";
import { Badge, Status } from "@/ui/status";
import { Code } from "@/ui/text";
import { useNarrow } from "../parts/rules/narrow";

interface SharedSet {
  setCode: string;
  name: string;
  state: string;
  allProjects: boolean;
  latestRevNo: number | null;
  linkedProjectCount: number;
}

interface Props {
  sharedSets: SharedSet[];
  createSetForm?: { code: string | null; name: string | null };
  limits: Limits;
}

function CreateForm({ onSaved }: { onSaved: () => void }) {
  const { createSetForm, limits } = useProps<Props>();
  const form = usePageForm("/rule-sets", { code: createSetForm?.code ?? "", name: createSetForm?.name ?? "" }, { onSaved });
  return (
    <Form form={form} save={t("rules.sets.createBtn")}>
      <Field label={t("rules.sets.code")} hint={t("rules.sets.codeHint")} error={form.error("code")}>
        {(control) => <Input {...control} {...form.bind("code")} required spellCheck={false} maxLength={32} pattern="[A-Z][A-Z0-9_]{0,31}" />}
      </Field>
      <Field label={t("rules.sets.name")} error={form.error("name")}>
        {(control) => <Input {...control} {...form.bind("name")} required maxLength={limits.ruleSetName} />}
      </Field>
    </Form>
  );
}

export default function RuleSetsPage() {
  const { sharedSets, createSetForm } = useProps<Props>();
  const { Page, Records } = useKit();
  const [creating, setCreating] = useState(!!createSetForm);
  const { ask, dialog } = useConfirm();
  const address = (set: SharedSet) => `/rule-sets/${encodeURIComponent(set.setCode)}`;
  const state = (set: SharedSet) => <Status state={set.state} tone={set.state === "ACTIVE" ? "good" : undefined}>{label("ruleSetState", set.state)}</Status>;
  const scope = (set: SharedSet) => (set.allProjects ? <Badge tone="good">{t("rules.set.allProjects")}</Badge> : t("rules.sets.linkedCount", set.linkedProjectCount));
  const retire = (set: SharedSet) =>
    ask({
      title: t("confirm.ruleSetRetire.title"),
      body: t("confirm.ruleSetRetire.body", set.setCode),
      submit: t("confirm.ruleSetRetire.submit"),
      action: `${address(set)}/retire`,
    });
  const narrow = useNarrow(sharedSets, (set) => `${set.setCode} ${set.name}`, {
    label: t("common.status"),
    options: ["ACTIVE", "RETIRED"].map((value) => ({ value, label: label("ruleSetState", value) })),
    of: (set) => set.state,
  });
  return (
    <Page
      title={t("nav.rule-sets")}
      description={t("rules.sets.intro")}
      primary={{ label: t("rules.sets.createTitle"), icon: <Plus />, onSelect: () => setCreating(true) }}
      actions={[{ label: t("rules.sets.openProjects"), href: "/projects" }]}
    >
      {narrow.bar}
      <Records
        key={narrow.key}
        name="rule-sets"
        label={t("rules.sets.listTitle")}
        rows={narrow.shown}
        rowKey={(set) => set.setCode}
        href={address}
        columns={[
          { key: "name", header: t("rules.sets.name"), main: true, cell: (set) => set.name },
          { key: "status", header: t("common.status"), cell: state },
          { key: "scope", header: t("rules.sets.scope"), cell: scope },
          { key: "rev", header: t("rules.revisions.rev"), align: "end", cell: (set) => set.latestRevNo ?? 0 },
          { key: "code", header: t("rules.sets.code"), cell: (set) => <Code className="text-muted">{set.setCode}</Code> },
        ]}
        item={(set) => ({
          title: <span className="line-clamp-1">{set.name}</span>,
          subtitle: set.setCode,
          status: state(set),
          facts: [scope(set), `${t("rules.revisions.rev")} ${set.latestRevNo ?? 0}`],
        })}
        actions={(set) => [
          set.state === "ACTIVE" && !set.allProjects && set.linkedProjectCount === 0 && { label: t("rules.sets.retire"), danger: true, onSelect: () => retire(set) },
        ]}
        empty={narrow.none ?? <Empty title={t("rules.sets.empty")} />}
      />
      <Dialog open={creating} onClose={() => setCreating(false)} title={t("rules.sets.createTitle")}>
        <CreateForm onSaved={() => setCreating(false)} />
      </Dialog>
      {dialog}
    </Page>
  );
}
