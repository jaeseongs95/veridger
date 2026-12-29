// SPDX-License-Identifier: AGPL-3.0-or-later
// The milestones and the specifications that a case is linked to, with the forms that link and unlink them.
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { Code } from "@/ui/text";
import type { CaseItem } from "./types";

interface Props extends Refusal {
  testCase: CaseItem;
  testsNavProject: string;
  availableMilestones: { id: string; name: string }[];
  milestoneLinkOperationKey: string;
  milestoneUnlinkOperationKeys: Record<string, string>;
  milestoneFormFailed?: boolean;
  caseSpecs: { id: string; title: string; status: string; linkNo: number; itemText: string | null }[];
  specLinkOperationKey: string;
  specUnlinkOperationKeys: Record<string, string>;
  typedSpecId?: string | null;
  editFormFailed: boolean;
}

const base = (id: string) => `/tests/${encodeURIComponent(id)}`;
const unlink = (address: string, fields: Record<string, string>) => router.post(address, { ...fields, remove: "true" }, { preserveScroll: true, preserveState: true });

function LinkMilestone() {
  const { testCase, availableMilestones, milestoneLinkOperationKey } = useProps<Props>();
  const form = usePageForm(`${base(testCase.id)}/milestones`, { milestoneId: availableMilestones[0]?.id ?? "" }, { hidden: { operationKey: milestoneLinkOperationKey }, quiet: true });
  return (
    <Form form={form} save={t("milestones.link")} look="secondary">
      <Field label={t("tests.cases.addMilestone")}>
        {(control) => <Select {...control} {...form.bind("milestoneId")} options={availableMilestones.map((one) => ({ value: one.id, label: one.name }))} />}
      </Field>
    </Form>
  );
}

export function CaseMilestones() {
  const page = useProps<Props>();
  const { testCase, availableMilestones } = page;
  const { Records } = useKit();
  type Linked = CaseItem["milestones"][number];
  const disabled = (one: Linked) => one.disabled && <Badge tone="warn">{t("tests.cases.disabled")}</Badge>;
  return (
    <Section id="case-milestones" title={t("tests.cases.milestones")} count={testCase.milestones.length}>
      {page.milestoneFormFailed && page.formErrorDetail && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      <Records
        name="case-milestones"
        label={t("tests.cases.milestones")}
        rows={testCase.milestones}
        rowKey={(one) => one.milestoneId}
        href={(one) => href("/tests", { project: page.testsNavProject, milestoneId: one.milestoneId })}
        columns={[
          { key: "name", header: t("milestones.column"), main: true, cell: (one) => one.milestoneName },
          { key: "state", header: t("common.status"), cell: disabled },
        ]}
        item={(one) => ({ title: one.milestoneName, status: disabled(one) })}
        actions={(one) => [
          {
            label: t("milestones.unlinkNamed", one.milestoneName),
            onSelect: () => unlink(`${base(testCase.id)}/milestones`, { milestoneId: one.milestoneId, operationKey: page.milestoneUnlinkOperationKeys[one.milestoneId] ?? "" }),
          },
        ]}
        empty={<p className="text-muted">{t("tests.cases.noMilestones")}</p>}
      />
      {availableMilestones.length > 0 && <LinkMilestone key={availableMilestones.map((one) => one.id).join()} />}
    </Section>
  );
}

function LinkSpec() {
  const { testCase, specLinkOperationKey, typedSpecId, fieldErrors } = useProps<Props>();
  const form = usePageForm<{ specId: string }>(
    `${base(testCase.id)}/specs`,
    { specId: typedSpecId ?? "" },
    { hidden: { operationKey: specLinkOperationKey }, quiet: true, onSaved: (): void => form.set("specId", "") },
  );
  return (
    <Form form={form} save={t("tests.cases.linkSpec")} look="secondary">
      <Field label={t("tests.cases.specId")} error={fieldErrors?.specId}>
        {(control) => <Input {...control} {...form.bind("specId")} required spellCheck={false} />}
      </Field>
    </Form>
  );
}

export function CaseSpecs() {
  const page = useProps<Props>();
  const { testCase, caseSpecs } = page;
  const { Records } = useKit();
  const refused = page.formErrorDetail && !page.editFormFailed && !page.milestoneFormFailed;
  type Spec = Props["caseSpecs"][number];
  const status = (spec: Spec) => <Badge state={spec.status}>{label("specStatus", spec.status)}</Badge>;
  return (
    <Section title={t("tests.cases.specs")} count={caseSpecs.length}>
      {refused && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      <Records
        name="case-specs"
        label={t("tests.cases.specs")}
        rows={caseSpecs}
        rowKey={(spec) => `${spec.id}#${spec.linkNo}`}
        href={(spec) => href("/specs/detail", { id: spec.id })}
        columns={[
          { key: "id", header: t("col.id"), cell: (spec) => <Code>{spec.id}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: (spec) => spec.title },
          { key: "status", header: t("common.status"), cell: status },
          { key: "item", header: t("tests.cases.specItem"), wrap: true, hidden: !caseSpecs.some((spec) => spec.itemText), cell: (spec) => spec.itemText },
        ]}
        item={(spec) => ({ title: spec.title, subtitle: spec.id, status: status(spec), facts: [spec.itemText] })}
        actions={(spec) => [
          {
            label: t("milestones.unlinkNamed", spec.id),
            onSelect: () =>
              unlink(`${base(testCase.id)}/specs`, { specId: spec.id, linkNo: String(spec.linkNo), operationKey: page.specUnlinkOperationKeys[`${spec.id}#${spec.linkNo}`] ?? "" }),
          },
        ]}
        empty={<p className="text-muted">{t("tests.cases.noSpecs")}</p>}
      />
      <LinkSpec />
    </Section>
  );
}
