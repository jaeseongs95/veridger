// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Card, Section } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { Code } from "@/ui/text";
import { ReauthGate, ReauthToken } from "./reauth";
import { Compare, GroupTitle } from "./text";
import { type Draft, type Rule, type Space, type WorkProps } from "./types";

function Changes({ current }: { current: Rule[] }) {
  const { preview, publishedRules } = useProps<WorkProps>();
  const { added, changed, retired } = preview.diff;
  const before = (ruleId: string) => current.find((rule) => rule.ruleId === ruleId) ?? publishedRules[ruleId];
  const group = (title: string, items: { ruleId: string; draft: Draft | null }[]) =>
    items.length > 0 && (
      <div className="space-y-3">
        <GroupTitle title={title} count={items.length} />
        {items.map(({ ruleId, draft }) => (
          <Card key={ruleId} className="space-y-3">
            <h4 className="font-semibold break-words">
              <Code className="mr-2 text-muted">{ruleId}</Code>
              {draft?.title ?? before(ruleId)?.title}
            </h4>
            <Compare before={before(ruleId)} after={draft} />
          </Card>
        ))}
      </div>
    );
  if (added.length + changed.length + retired.length === 0) return null;
  return (
    <Section title={t("rules.diff.title")}>
      {group(t("rules.diff.addedName"), added.map((draft) => ({ ruleId: draft.ruleId, draft })))}
      {group(t("rules.diff.changedName"), changed.map((draft) => ({ ruleId: draft.ruleId, draft })))}
      {group(t("rules.diff.retiredName"), retired.map((ruleId) => ({ ruleId, draft: null })))}
    </Section>
  );
}

function PublishForm({ space, onSaved }: { space: Space; onSaved: () => void }) {
  const { draftRev, refusedPublication } = useProps<WorkProps>();
  const form = usePageForm(`${space.path}/publish`, { reason: refusedPublication?.reason ?? "", reauthToken: "" }, { onSaved, hidden: { expectedDraftRev: draftRev } });
  return (
    <ReauthGate required={space.global}>
      <Form form={form.outdated ? { ...form, refusal: t("rules.publish.outdated") } : form} save={t("rules.publish.submit")}>
        <ReauthToken required={space.global} bind={form.bind("reauthToken")} error={form.error("reauthToken")} />
        <Field label={t("rules.publish.reason")} hint={t("rules.publish.reasonHint")} error={form.error("publishReason")}>
          {(control) => <Textarea {...control} {...form.bind("reason")} required rows={3} minLength={10} maxLength={1000} />}
        </Field>
      </Form>
    </ReauthGate>
  );
}

export function Publish({ space, current, delegated }: { space: Space; current: Rule[]; delegated?: boolean }) {
  const { preview, projectNames, refusedPublication } = useProps<WorkProps>();
  const { Records } = useKit();
  const [open, setOpen] = useState(!!refusedPublication);
  const close = () => setOpen(false);
  const { added, changed, retired } = preview.diff;
  const name = (projectId: string) => projectNames[projectId] ?? projectId;
  // the server refuses a publication that changes nothing
  if (preview.noChange) return <p className="text-muted">{t("rules.publish.nothing")}</p>;
  const numbers: [string, number][] = [
    [t("rules.publish.ruleCount"), added.length + changed.length + retired.length],
    [t("rules.publish.ruleUsage"), preview.activeRuleCount],
    [t("rules.publish.affectedCount"), preview.affectedProjects.length],
  ];
  return (
    <>
      {delegated && <Notice tone="warn">{t("rules.publish.delegatedNotice")}</Notice>}
      <Section
        title={t("rules.publish.title")}
        actions={
          <>
            <Badge tone="neutral">{t("rules.publish.draftRev", preview.draftRev)}</Badge>
            <Button look="primary" aria-haspopup="dialog" onClick={() => setOpen(true)}>
              {t("rules.publish.submit")}
            </Button>
          </>
        }
      >
        <dl className="flex flex-wrap gap-x-6 gap-y-1">
          {numbers.map(([term, value]) => (
            <div key={term} className="flex gap-2">
              <dt className="text-muted">{term}</dt>
              <dd className="tabular-nums">{value}</dd>
            </div>
          ))}
        </dl>
        {preview.affectedProjects.length > 0 && (
          <Records
            label={t("rules.publish.affectedCount")}
            rows={preview.affectedProjects}
            rowKey={(project) => project.projectId}
            columns={[
              { key: "project", header: t("common.project"), main: true, cell: (project) => <span title={project.projectId}>{name(project.projectId)}</span> },
              { key: "bytes", header: t("rules.publish.byteUsage"), align: "end", cell: (project) => count(project.canonicalBytes) },
            ]}
            item={(project) => ({ title: name(project.projectId), facts: [`${t("rules.publish.byteUsage")}: ${count(project.canonicalBytes)}`] })}
            empty={null}
          />
        )}
      </Section>
      <Changes current={current} />
      <Dialog open={open} onClose={close} title={t("rules.publish.submit")}>
        <PublishForm space={space} onSaved={close} />
      </Dialog>
    </>
  );
}
