// SPDX-License-Identifier: AGPL-3.0-or-later
// What a case is linked to: the milestones and the specifications, with the forms that link and unlink them, and the records it checks.
import { X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { ask } from "@/lib/ask";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { useLate } from "@/lib/late";
import { href, recordHref } from "@/lib/links";
import { postOnce } from "@/lib/requests";
import type { Refusal } from "@/lib/types";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { Code, TextLink } from "@/ui/text";
import type { CaseItem } from "./types";

interface Ref {
  entity: string;
  id: string;
}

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
  checkedRecords: Ref[];
  indirectRecords: Ref[];
  recordTitles?: Record<string, string>;
}

const base = (id: string) => `/tests/${encodeURIComponent(id)}`;
/** A link form is one line above its list, starting where the list does; on a phone its input takes the whole width. */
const LINE = "flex max-w-full flex-wrap items-end gap-2";
const unlink = (address: string, fields: Record<string, string>) =>
  postOnce(address, { ...fields, remove: "true" }, { preserveScroll: true, preserveState: true });

function LinkMilestone() {
  const { testCase, availableMilestones, milestoneLinkOperationKey } = useProps<Props>();
  // no milestone is chosen for the person: one press of the button would link the first of the list by mistake
  const form = usePageForm(
    `${base(testCase.id)}/milestones`,
    { milestoneId: "" },
    { hidden: { operationKey: milestoneLinkOperationKey }, quiet: true },
  );
  return (
    <Form form={form} save={t("milestones.link")} look="secondary" blocked={!form.data.milestoneId} className={LINE}>
      <Field label={t("tests.cases.addMilestone")} className="w-full sm:w-64">
        {(control) => (
          <Select
            {...control}
            {...form.bind("milestoneId")}
            options={[
              { value: "", label: t("tests.cases.chooseMilestone") },
              ...availableMilestones.map((one) => ({ value: one.id, label: one.name })),
            ]}
          />
        )}
      </Field>
    </Form>
  );
}

/** The unlinking of a row: short words to see, with what is unlinked in the name of the button. */
const Unlink = ({ name, onClick }: { name: string; onClick: () => void }) => (
  <Button look="ghost" className="text-muted" icon={<X />} aria-label={t("milestones.unlinkNamed", name)} onClick={onClick}>
    {t("milestones.unlinkConfirm.submit")}
  </Button>
);

export function CaseMilestones() {
  const page = useProps<Props>();
  const { testCase, availableMilestones } = page;
  const { Records, device } = useKit();
  const confirm = useConfirm();
  const phone = device === "phone";
  type Linked = CaseItem["milestones"][number];
  const disabled = (one: Linked) => one.disabled && <Badge tone="warn">{t("tests.cases.disabled")}</Badge>;
  const address = (one: Linked) => href("/tests", { project: page.testsNavProject, milestoneId: one.milestoneId });
  const name = (one: Linked) => <TextLink href={address(one)}>{one.milestoneName}</TextLink>;
  // asked first: linked again, the results from before are no longer counted
  const unlinkCell = (one: Linked) => (
    <Unlink
      name={one.milestoneName}
      onClick={() =>
        confirm.ask({
          title: t("tests.cases.unlinkConfirm", one.milestoneName),
          body: t("tests.cases.unlinkConfirm.body"),
          submit: t("milestones.unlinkConfirm.submit"),
          action: `${base(testCase.id)}/milestones`,
          fields: { milestoneId: one.milestoneId, operationKey: page.milestoneUnlinkOperationKeys[one.milestoneId] ?? "", remove: "true" },
        })
      }
    />
  );
  return (
    <Section
      id="case-milestones"
      quiet
      title={t("tests.cases.milestones")}
      description={testCase.milestones.length > 1 && t("tests.cases.newestFirst")}
    >
      {page.milestoneFormFailed && page.formErrorDetail && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      {availableMilestones.length > 0 && <LinkMilestone key={availableMilestones.map((one) => one.id).join()} />}
      <Records
        name="case-milestones"
        label={t("tests.cases.milestones")}
        rows={testCase.milestones}
        rowKey={(one) => one.milestoneId}
        columns={[
          { key: "name", header: t("milestones.column"), main: true, cell: name },
          { key: "state", header: t("common.status"), hidden: !testCase.milestones.some((one) => one.disabled), cell: disabled },
          { key: "unlink", header: t("ui.actions"), align: "end", essential: true, cell: unlinkCell },
        ]}
        // the row of a phone holds its link and its button on one line, so it is not a link as a whole
        item={(one) => ({
          title: phone ? (
            <span className="flex items-center justify-between gap-2">
              <span className="min-w-0 wrap-anywhere">{name(one)}</span>
              {unlinkCell(one)}
            </span>
          ) : (
            name(one)
          ),
          status: disabled(one),
        })}
        empty={<p className="text-muted">{t("tests.cases.noMilestones")}</p>}
      />
      {confirm.dialog}
    </Section>
  );
}

interface Found {
  entity: string;
  id: string;
  title: string;
}

/** What the search of the console answered for a typed text. */
interface Answer {
  text: string;
  specs: Found[];
  /** More was found than was answered, so that specifications can be among the rest. */
  more?: boolean;
  failed?: boolean;
}

const UNASKED: Answer = { text: "", specs: [] };

/** The specifications that the search of the console finds for what is typed. Without an answer the number can still be typed. */
function useSpecSearch(typed: string, project: string) {
  const text = typed.trim();
  const [answer, setAnswer] = useState(UNASKED);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    setAnswer(UNASKED);
    if (!text) return;
    const request = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const response = await ask(href("/api/search", { q: text, project }), {
          cache: "no-store",
          headers: { Accept: "application/json" },
          signal: request.signal,
        });
        if (!response.ok) throw new Error(`the search answered ${response.status}`);
        const { items, more } = (await response.json()) as { items: Found[]; more: boolean };
        // an answer that was read after a newer search began belongs to the old text
        if (!request.signal.aborted)
          setAnswer({ text, specs: items.filter((one) => one.entity.toLowerCase() === "spec").slice(0, 5), more });
      } catch (failure) {
        // a search that a newer one replaced is no failure
        if (request.signal.aborted) return;
        console.error("the specifications could not be searched", failure);
        setAnswer({ text, specs: [], failed: true });
      }
    }, 300);
    return () => {
      clearTimeout(timer);
      request.abort();
    };
  }, [text, project, attempt]);
  const waiting = text !== answer.text;
  // the answer of an older text is not shown, not even before the effect above has run
  return { answer: waiting ? UNASKED : answer, waiting, retry: () => setAttempt((before) => before + 1) };
}

function LinkSpec() {
  const { testCase, testsNavProject, specLinkOperationKey, typedSpecId, fieldErrors } = useProps<Props>();
  const form = usePageForm<{ specId: string }>(
    `${base(testCase.id)}/specs`,
    { specId: typedSpecId ?? "" },
    { hidden: { operationKey: specLinkOperationKey }, quiet: true, onSaved: (): void => form.set("specId", "") },
  );
  const input = useRef<HTMLInputElement>(null);
  const { answer, waiting, retry } = useSpecSearch(form.data.specId, testsNavProject);
  const late = useLate(waiting);
  const choices = answer.specs.filter((one) => one.id !== form.data.specId);
  const none = !!answer.text && !answer.failed && answer.specs.length === 0;
  return (
    <Form form={form} save={t("tests.cases.linkSpec")} look="secondary" className={LINE}>
      <Field label={t("tests.cases.specId")} hint={t("tests.cases.specIdHelp")} error={fieldErrors?.specId} className="w-full sm:w-80">
        {(control) => <Input {...control} {...form.bind("specId")} ref={input} required spellCheck={false} />}
      </Field>
      <output className="w-full text-sm text-muted empty:hidden">
        {late ? t("ui.find.busy") : answer.failed ? t("ui.find.failed") : none ? t(answer.more ? "ui.find.more" : "ui.nothingFound") : null}
      </output>
      {answer.failed && (
        <Button
          onClick={() => {
            // the button goes with the failure, so the focus goes back to the words
            input.current?.focus();
            retry();
          }}
        >
          {t("error.page.retry")}
        </Button>
      )}
      {choices.length > 0 && (
        <ul aria-label={t("tests.cases.specFound")} className="w-full max-w-160 divide-y rounded-md border">
          {choices.map((one) => (
            <li key={one.id}>
              <Button look="ghost" className="w-full justify-start" onClick={() => form.set("specId", one.id)}>
                <Code className="text-muted">{one.id}</Code>
                <span className="truncate">{one.title}</span>
              </Button>
            </li>
          ))}
        </ul>
      )}
    </Form>
  );
}

export function CaseSpecs() {
  const page = useProps<Props>();
  const { testCase, caseSpecs } = page;
  const { Records, device } = useKit();
  const phone = device === "phone";
  const refused = page.formErrorDetail && !page.editFormFailed && !page.milestoneFormFailed;
  type Spec = Props["caseSpecs"][number];
  const status = (spec: Spec) => <Badge state={spec.status}>{label("specStatus", spec.status)}</Badge>;
  const title = (spec: Spec) => <TextLink href={href("/specs/detail", { id: spec.id })}>{spec.title}</TextLink>;
  const unlinkCell = (spec: Spec) => (
    <Unlink
      name={spec.id}
      onClick={() =>
        unlink(`${base(testCase.id)}/specs`, {
          specId: spec.id,
          linkNo: String(spec.linkNo),
          operationKey: page.specUnlinkOperationKeys[`${spec.id}#${spec.linkNo}`] ?? "",
        })
      }
    />
  );
  return (
    <Section quiet title={t("tests.cases.specs")}>
      {refused && (
        <Notice tone="bad" alert>
          {page.formErrorDetail}
        </Notice>
      )}
      <LinkSpec />
      <Records
        name="case-specs"
        label={t("tests.cases.specs")}
        rows={caseSpecs}
        rowKey={(spec) => `${spec.id}#${spec.linkNo}`}
        columns={[
          { key: "id", header: t("col.id"), cell: (spec) => <Code>{spec.id}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "status", header: t("common.status"), essential: true, cell: status },
          {
            key: "item",
            header: t("tests.cases.specItem"),
            wrap: true,
            hidden: !caseSpecs.some((spec) => spec.itemText),
            cell: (spec) => spec.itemText,
          },
          { key: "unlink", header: t("ui.actions"), align: "end", essential: true, cell: unlinkCell },
        ]}
        item={(spec) => ({
          title: title(spec),
          subtitle: spec.id,
          status: status(spec),
          facts: phone ? [spec.itemText, unlinkCell(spec)] : [spec.itemText],
        })}
        empty={<p className="text-muted">{t("tests.cases.noSpecs")}</p>}
      />
    </Section>
  );
}

/** The records that the case checks, itself or through another record; an issue, a specification and a task with its title. */
export function CaseRecords() {
  const { checkedRecords, indirectRecords, recordTitles } = useProps<Props>();
  const { Records } = useKit();
  const rows = [
    ...checkedRecords.map((one) => ({ ...one, relation: t("tests.links.direct") })),
    ...indirectRecords.map((one) => ({ ...one, relation: t("tests.links.indirect") })),
  ];
  type Row = (typeof rows)[number];
  const kind = (one: Row) => label("entity", one.entity);
  const title = (one: Row) => recordTitles?.[one.id];
  return (
    <Section quiet title={t("tests.links.records")} description={indirectRecords.length > 0 && t("tests.cases.indirect.help")}>
      <Records
        name="case-records"
        label={t("tests.links.records")}
        rows={rows}
        rowKey={(one) => `${one.relation} ${one.entity} ${one.id}`}
        href={(one) => recordHref(one.entity, one.id)}
        columns={[
          { key: "id", header: t("col.id"), cell: (one) => <Code>{one.id}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "kind", header: t("col.kind"), cell: kind },
          { key: "relation", header: t("item.relation"), cell: (one) => <span className="text-muted">{one.relation}</span> },
        ]}
        item={(one) => ({ title: title(one) ?? one.id, subtitle: title(one) && one.id, facts: [kind(one), one.relation] })}
        empty={<p className="text-muted">{t("tests.cases.records.none")}</p>}
      />
    </Section>
  );
}
