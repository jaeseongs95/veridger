// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Ask } from "@/ui/confirm";
import { useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Field, Select } from "@/ui/field";
import { Card, Empty, Section } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code, CopyButton, Time } from "@/ui/text";
import { GroupTitle, RuleBrief, RuleContent } from "./text";
import type { Revision, Rule, Space, WorkProps } from "./types";

function Group({ title, rules }: { title: string; rules: { id: string; version?: string; rule: Rule; show: "brief" | "full" | "title" }[] }) {
  if (rules.length === 0) return null;
  return (
    <div className="space-y-3">
      <GroupTitle title={title} count={rules.length} />
      {rules.map(({ id, version, rule, show }) => (
        <Card key={id} className="space-y-2">
          <p className="flex gap-2 text-muted">
            <Code>{id}</Code>
            {version}
          </p>
          {show === "brief" && <RuleBrief rule={rule} />}
          {show === "full" && <RuleContent rule={rule} />}
          {show === "title" && <p className="font-semibold">{rule.title}</p>}
        </Card>
      ))}
    </div>
  );
}

function Comparison({ space }: { space: Space }) {
  const { revisions, fromRev, toRev, revDiff } = useProps<WorkProps>();
  const [from, setFrom] = useState(String(fromRev ?? 0));
  const [to, setTo] = useState(String(toRev ?? ""));
  const options = revisions.map((revision) => ({ value: String(revision.revNo), label: String(revision.revNo) }));
  return (
    <Section title={t("rules.revisions.diffTitle")}>
      <form
        className="flex flex-wrap items-end gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          router.get(href(space.path, { tab: "revisions", fromRev: from, toRev: to }), {}, { preserveScroll: true });
        }}
      >
        <Field label={t("rules.revisions.fromRev")}>
          {(control) => <Select {...control} value={from} onChange={(event) => setFrom(event.target.value)} options={[{ value: "0", label: t("rules.revisions.revZero") }, ...options]} />}
        </Field>
        <Field label={t("rules.revisions.toRev")}>{(control) => <Select {...control} value={to} onChange={(event) => setTo(event.target.value)} options={options} />}</Field>
        <Button type="submit">{t("rules.revisions.compare")}</Button>
      </form>
      {revDiff && revDiff.added.length + revDiff.changed.length + revDiff.retired.length === 0 && <p className="text-muted">{t("rules.revisions.diffNone")}</p>}
      {revDiff && (
        <>
          <Group title={t("rules.diff.addedName")} rules={revDiff.added.map((rule) => ({ id: rule.ruleId, rule, show: "brief" }))} />
          <Group
            title={t("rules.diff.changedName")}
            rules={revDiff.changed.map((one) => ({ id: one.ruleId, version: `v${one.fromVerNo} → v${one.toVerNo}`, rule: one.rule, show: "full" }))}
          />
          <Group title={t("rules.diff.retiredName")} rules={revDiff.retired.map((rule) => ({ id: rule.ruleId, rule, show: "title" }))} />
        </>
      )}
    </Section>
  );
}

export function Revisions({ space, ask }: { space: Space; ask: Ask }) {
  const { revisions, draftCount, draftRev } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const revert = (revNo: number) =>
    ask({
      title: t("rules.revisions.revertAction"),
      body: t("rules.revisions.revertConfirm", revNo, draftCount),
      submit: t("rules.revisions.revertConfirmBtn"),
      action: `${space.path}/revert`,
      fields: { revNo: String(revNo), expectedDraftRev: String(draftRev) },
    });
  const publisher = (revision: Revision) => (
    <span className="inline-flex items-center gap-2">
      {names.session(revision.publishedBy, revision.publishedAt)}
      {revision.delegated && <Badge tone="warn">{t("rules.revisions.delegated")}</Badge>}
    </span>
  );
  const sha = (revision: Revision) => (
    <span className="inline-flex items-center gap-1">
      <span title={revision.sha256}>
        <Code>{revision.sha256.slice(0, 12)}…</Code>
      </span>
      <CopyButton text={revision.sha256} />
    </span>
  );
  return (
    <>
      <Section title={t("rules.revisions.title")} count={revisions.length}>
        <Records
          label={t("rules.revisions.title")}
          rows={revisions}
          rowKey={(revision) => revision.revNo}
          columns={[
            { key: "rev", header: t("rules.revisions.rev"), cell: (revision) => revision.revNo },
            { key: "reason", header: t("history.reason"), main: true, cell: (revision) => <span title={revision.reason}>{revision.reason}</span> },
            { key: "publisher", header: t("rules.revisions.publisher"), cell: publisher },
            { key: "at", header: t("col.at"), cell: (revision) => <Time at={revision.publishedAt} /> },
            { key: "sha", header: t("rules.revisions.sha"), desktopOnly: true, cell: sha },
          ]}
          item={(revision) => ({
            title: revision.reason,
            subtitle: `${t("rules.revisions.rev")} ${revision.revNo}`,
            facts: [publisher(revision), <Time key="at" at={revision.publishedAt} />, revision.sha256.slice(0, 12)],
          })}
          actions={(revision) => [{ label: t("rules.revisions.revertAction"), onSelect: () => revert(revision.revNo) }]}
          empty={<Empty title={t("rules.revisions.empty")} />}
        />
      </Section>
      {revisions.length > 0 && <Comparison space={space} />}
    </>
  );
}
