// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Ask } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import { RuleEditor } from "./draft-form";
import { Compare, PhoneTitle } from "./text";
import type { Draft, Rule, Space, WorkProps } from "./types";

/** A question quotes the beginning of a long title: the whole of it would push the question and its buttons off the screen. */
const quoted = (title: string) => (title.length > 60 ? `${title.slice(0, 60)}…` : title);

/** The changes that wait to be published. A row opens what it does to its rule. */
export function Drafts({ space, current, ask }: { space: Space; current: Rule[]; ask: Ask }) {
  const { drafts, draftRev, publishedRules, editDraft } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  // a refused edit comes back with its form open
  const [opened, setOpened] = useState<string | null>(editDraft?.ruleId ?? null);
  const [editing, setEditing] = useState(!!editDraft);
  const close = () => {
    setOpened(null);
    setEditing(false);
  };
  const edit = (ruleId: string) => {
    setOpened(ruleId);
    setEditing(true);
  };
  const before = (draft: Draft) => current.find((rule) => rule.ruleId === draft.ruleId) ?? publishedRules[draft.ruleId];
  const discard = (ruleId: string) => {
    close();
    ask({
      title: t("rules.draft.discardTitle"),
      body: t("rules.draft.discardConfirm", quoted(drafts.filter((one) => one.ruleId === ruleId).map(title)[0] ?? ruleId), ruleId),
      submit: t("rules.draft.discardConfirmBtn"),
      action: `${space.path}/drafts/delete`,
      fields: { ruleId, expectedDraftRev: String(draftRev) },
    });
  };
  const kind = (draft: Draft) => <Badge tone={draft.action === "RETIRE" ? "bad" : "info"}>{label("ruleAction", draft.action)}</Badge>;
  const title = (draft: Draft) => draft.title ?? before(draft)?.title ?? draft.ruleId;
  const level = (draft: Draft) => {
    const value = draft.level ?? before(draft)?.level;
    return value ? label("ruleLevel", value) : "";
  };
  const origin = (draft: Draft) => (draft.originAuthor === null ? t("rules.draft.originOwner") : `${t("rules.draft.originProposal")} · ${names.session(draft.originAuthor)}`);
  const draft = drafts.find((one) => one.ruleId === opened);
  return (
    <>
      <Records
        name="rule-drafts"
        label={t("rules.draft.title")}
        rows={drafts}
        rowKey={(one) => one.ruleId}
        onOpen={(one) => setOpened(one.ruleId)}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "kind", header: t("col.kind"), essential: true, cell: kind },
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.ruleId}</Code> },
          { key: "level", header: t("rules.field.level"), cell: level },
          { key: "origin", header: t("rules.draft.origin"), desktopOnly: true, cell: origin },
        ]}
        item={(one) => ({ title: <PhoneTitle>{title(one)}</PhoneTitle>, subtitle: one.ruleId, status: kind(one), facts: [level(one), origin(one)] })}
        actions={
          space.editable
            ? (one) => [
                one.action !== "RETIRE" && { label: t("common.edit"), onSelect: () => edit(one.ruleId) },
                { label: t("rules.draft.discard"), danger: true, onSelect: () => discard(one.ruleId) },
              ]
            : undefined
        }
        empty={null}
      />
      <Dialog open={!!draft} onClose={close} title={draft ? (editing ? `${t("common.edit")}: ${title(draft)}` : title(draft)) : ""} description={draft?.ruleId} side wide={editing}>
        {draft && editing && <RuleEditor key={draft.ruleId} space={space} rules={current} draft={draft} sent={editDraft?.ruleId === draft.ruleId ? editDraft : undefined} onSaved={close} />}
        {draft && !editing && (
          <div className="space-y-3">
            {kind(draft)}
            <p className="text-sm text-muted">
              {t("rules.draft.origin")}: {origin(draft)}
              {draft.originProposalId && <Code className="ml-2">{draft.originProposalId}</Code>}
            </p>
            <Compare before={before(draft)} after={draft.action === "RETIRE" ? null : draft} />
            {space.editable && (
              <DialogFooter>
                <Button look="danger" aria-label={`${t("rules.draft.discard")}: ${draft.ruleId}`} onClick={() => discard(draft.ruleId)}>
                  {t("rules.draft.discard")}
                </Button>
                {draft.action !== "RETIRE" && <Button onClick={() => setEditing(true)}>{t("common.edit")}</Button>}
              </DialogFooter>
            )}
          </div>
        )}
      </Dialog>
    </>
  );
}
