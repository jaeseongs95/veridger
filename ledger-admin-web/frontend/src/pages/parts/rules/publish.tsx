// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import type { Ask } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Field, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Notice } from "@/ui/status";
import { Drafts } from "./drafts";
import { ReauthGate, ReauthToken } from "./reauth";
import { type Rule, type Space, type WorkProps } from "./types";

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

function AffectedProjects() {
  const { preview, projectNames } = useProps<WorkProps>();
  const { Records } = useKit();
  const name = (projectId: string) => projectNames[projectId] ?? projectId;
  const { shown, more } = useFew(preview.affectedProjects);
  return (
    <div className="space-y-3">
      <Records
        name="rule-publish-projects"
        paged
        label={t("rules.publish.affectedCount")}
        rows={shown}
        rowKey={(project) => project.projectId}
        columns={[
          { key: "project", header: t("common.project"), main: true, cell: (project) => <span title={project.projectId}>{name(project.projectId)}</span> },
          { key: "rules", header: t("rules.publish.projectRules"), align: "end", essential: true, cell: (project) => count(project.totalRules) },
        ]}
        item={(project) => ({ title: name(project.projectId), facts: [`${t("rules.publish.projectRules")}: ${count(project.totalRules)}`] })}
        empty={null}
      />
      {more}
    </div>
  );
}

export function Publish({ space, current, ask, delegated }: { space: Space; current: Rule[]; ask: Ask; delegated?: boolean }) {
  const { preview, drafts, refusedPublication } = useProps<WorkProps>();
  const [open, setOpen] = useState(!!refusedPublication);
  const close = () => setOpen(false);
  // the server refuses a publication that changes nothing
  const nothing = <p className="text-muted">{t("rules.publish.nothing")}</p>;
  if (preview.noChange && drafts.length === 0) return nothing;
  const now = current.filter((rule) => rule.setCode === space.ownSet).length;
  // the one project that a set of a project changes is the project of the page
  const ofProject = space.path.startsWith("/projects/");
  const affected = preview.affectedProjects.length > (ofProject ? 1 : 0);
  // the page of a project speaks of its rules; "set" is a word of the pages of the shared sets
  const total =
    preview.activeRuleCount === now
      ? t(ofProject ? "rules.publish.projectRuleTotal" : "rules.publish.ruleTotal", preview.activeRuleCount)
      : t(ofProject ? "rules.publish.projectRuleTotalChange" : "rules.publish.ruleTotalChange", preview.activeRuleCount, now);
  return (
    <>
      {delegated && <Notice tone="warn">{t("rules.publish.delegatedNotice")}</Notice>}
      {preview.noChange ? (
        nothing
      ) : (
        <Section
          title={t("rules.publish.title")}
          actions={
            <Button look="primary" aria-haspopup="dialog" onClick={() => setOpen(true)}>
              {t("rules.publish.submit")}
            </Button>
          }
        >
          <p className="text-muted">
            {total}
            {" · "}
            {t("rules.publish.byKind", preview.diff.added.length, preview.diff.changed.length, preview.diff.retired.length)}
          </p>
        </Section>
      )}
      <Parts inside
        parts={[
          drafts.length > 0 && { key: "changes", title: t("rules.publish.changesTab"), content: <Drafts space={space} current={current} ask={ask} /> },
          affected && { key: "projects", title: t("rules.publish.affected"), count: preview.affectedProjects.length, content: <AffectedProjects /> },
        ]}
      />
      <Dialog open={open} onClose={close} title={t("rules.publish.submit")}>
        <PublishForm space={space} onSaved={close} />
      </Dialog>
    </>
  );
}
