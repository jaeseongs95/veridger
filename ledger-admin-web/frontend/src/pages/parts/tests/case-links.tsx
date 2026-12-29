// SPDX-License-Identifier: AGPL-3.0-or-later
// The milestones and the specifications that a case is linked to, with the forms that link and unlink them.
import { router } from "@inertiajs/react";
import { X } from "lucide-react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { Button } from "@/ui/button";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { TextLink } from "@/ui/text";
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
const Lines = ({ children }: { children: React.ReactNode }) => <ul className="divide-y rounded-lg border bg-surface">{children}</ul>;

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
  return (
    <Section id="case-milestones" title={t("tests.cases.milestones")} count={testCase.milestones.length}>
      {page.milestoneFormFailed && page.formErrorDetail && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      {testCase.milestones.length === 0 ? (
        <p className="text-muted">{t("tests.cases.noMilestones")}</p>
      ) : (
        <Lines>
          {testCase.milestones.map((one) => (
            <li key={one.milestoneId} className="flex flex-wrap items-center gap-x-3 py-1 pr-1 pl-4">
              <TextLink href={href("/tests", { project: page.testsNavProject, milestoneId: one.milestoneId })}>{one.milestoneName}</TextLink>
              {one.disabled && <Badge tone="warn">{t("tests.cases.disabled")}</Badge>}
              <Button
                look="ghost"
                className="ml-auto"
                label={t("milestones.unlinkNamed", one.milestoneName)}
                icon={<X />}
                onClick={() => unlink(`${base(testCase.id)}/milestones`, { milestoneId: one.milestoneId, operationKey: page.milestoneUnlinkOperationKeys[one.milestoneId] ?? "" })}
              />
            </li>
          ))}
        </Lines>
      )}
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
  const refused = page.formErrorDetail && !page.editFormFailed && !page.milestoneFormFailed;
  return (
    <Section title={t("tests.cases.specs")} count={caseSpecs.length}>
      {refused && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      {caseSpecs.length === 0 ? (
        <p className="text-muted">{t("tests.cases.noSpecs")}</p>
      ) : (
        <Lines>
          {caseSpecs.map((spec) => (
            <li key={`${spec.id}#${spec.linkNo}`} className="flex flex-wrap items-center gap-x-3 py-2 pr-1 pl-4">
              <TextLink href={href("/specs/detail", { id: spec.id })}>
                {spec.id} - {spec.title}
              </TextLink>
              <Badge state={spec.status}>{label("specStatus", spec.status)}</Badge>
              <Button
                look="ghost"
                className="ml-auto"
                label={t("milestones.unlinkNamed", spec.id)}
                icon={<X />}
                onClick={() =>
                  unlink(`${base(testCase.id)}/specs`, { specId: spec.id, linkNo: String(spec.linkNo), operationKey: page.specUnlinkOperationKeys[`${spec.id}#${spec.linkNo}`] ?? "" })
                }
              />
              {spec.itemText && <p className="basis-full text-sm text-muted">{spec.itemText}</p>}
            </li>
          ))}
        </Lines>
      )}
      <LinkSpec />
    </Section>
  );
}
