// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Ask } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Select } from "@/ui/field";
import { Empty, Section } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import { Badge } from "@/ui/status";
import { Code, CopyButton, Time } from "@/ui/text";
import { RuleBrief, RuleContent } from "./text";
import type { Revision, Rule, Space, WorkProps } from "./types";

interface Compared {
  /** What the change does to the rule, as a word. */
  kind: string;
  ruleId: string;
  version: string;
  rule: Rule;
  added?: boolean;
}

/** The rules that differ between two revisions. A row opens the rule. */
function Differences({ rows }: { rows: Compared[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const one = rows.find((row) => row.ruleId === opened);
  const level = (row: Compared) => label("ruleLevel", row.rule.level);
  return (
    <>
      <Records
        name="rule-differences"
        label={t("rules.revisions.diffTitle")}
        rows={rows}
        rowKey={(row) => row.ruleId}
        onOpen={(row) => setOpened(row.ruleId)}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: (row) => row.rule.title },
          { key: "kind", header: t("col.kind"), cell: (row) => row.kind },
          { key: "id", header: t("col.id"), cell: (row) => <Code className="text-muted">{row.ruleId}</Code> },
          { key: "level", header: t("rules.field.level"), cell: level },
          { key: "version", header: t("col.version"), cell: (row) => row.version },
        ]}
        item={(row) => ({ title: row.rule.title, subtitle: row.ruleId, status: row.kind, facts: [level(row), row.version] })}
        empty={null}
      />
      <Dialog open={!!one} onClose={() => setOpened(null)} title={one ? `${one.kind}: ${one.ruleId}` : ""} side wide>
        {one && (
          <div className="space-y-3">
            {one.version && <p className="text-muted">{one.version}</p>}
            {one.added ? <RuleBrief rule={one.rule} /> : <RuleContent rule={one.rule} />}
          </div>
        )}
      </Dialog>
    </>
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
          router.get(href(space.path, { tab: "revisions", fromRev: from, toRev: to }), {}, { preserveScroll: true, preserveState: true });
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
        <Differences
          rows={[
            ...revDiff.added.map((rule) => ({ kind: t("rules.diff.addedName"), ruleId: rule.ruleId, version: `v${rule.verNo}`, rule, added: true })),
            ...revDiff.changed.map((one) => ({ kind: t("rules.diff.changedName"), ruleId: one.ruleId, version: `v${one.fromVerNo} → v${one.toVerNo}`, rule: one.rule })),
            ...revDiff.retired.map((rule) => ({ kind: t("rules.diff.retiredName"), ruleId: rule.ruleId, version: `v${rule.verNo}`, rule })),
          ]}
        />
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
  const list = (
    <Records
      name="rule-revisions"
      label={t("rules.revisions.title")}
      rows={revisions}
      rowKey={(revision) => revision.revNo}
      columns={[
        { key: "no", header: t("rules.revisions.rev"), cell: (revision) => revision.revNo },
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
  );
  return (
    <Parts inside
      parts={[
        { key: "revisions", title: t("rules.revisions.title"), count: revisions.length, content: list },
        revisions.length > 0 && { key: "compare", title: t("rules.revisions.diffTitle"), content: <Comparison space={space} /> },
      ]}
    />
  );
}
