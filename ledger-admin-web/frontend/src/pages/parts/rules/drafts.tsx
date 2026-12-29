// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Ask } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import { Compare } from "./text";
import { type Draft, type Rule, type Space, tabHref, type WorkProps } from "./types";

/** How many changes wait, and the way to them: they are read, discarded and published on their own tab. */
export function DraftsWaiting({ space }: { space: Space }) {
  const { drafts } = useProps<WorkProps>();
  if (drafts.length === 0) return null;
  return (
    <p className="flex flex-wrap items-center gap-3">
      {t("rules.draft.waiting", drafts.length)}
      <ButtonLink href={tabHref(space, "publish")}>{t("rules.tab.publish")}</ButtonLink>
    </p>
  );
}

/** The changes that wait to be published. A row opens what it does to its rule. */
export function Drafts({ space, current, ask }: { space: Space; current: Rule[]; ask: Ask }) {
  const { drafts, draftRev, publishedRules } = useProps<WorkProps>();
  const { Records } = useKit();
  const names = useNames();
  const [opened, setOpened] = useState<string | null>(null);
  const before = (draft: Draft) => current.find((rule) => rule.ruleId === draft.ruleId) ?? publishedRules[draft.ruleId];
  const discard = (ruleId: string) => {
    setOpened(null);
    ask({
      title: t("rules.draft.discardTitle"),
      body: t("rules.draft.discardConfirm", ruleId),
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
          { key: "kind", header: t("col.kind"), cell: kind },
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.ruleId}</Code> },
          { key: "level", header: t("rules.field.level"), cell: level },
          { key: "origin", header: t("rules.draft.origin"), desktopOnly: true, cell: origin },
        ]}
        item={(one) => ({ title: title(one), subtitle: one.ruleId, status: kind(one), facts: [level(one), origin(one)] })}
        actions={space.editable ? (one) => [{ label: t("rules.draft.discard"), danger: true, onSelect: () => discard(one.ruleId) }] : undefined}
        empty={null}
      />
      <Dialog open={!!draft} onClose={() => setOpened(null)} title={draft ? title(draft) : ""} description={draft?.ruleId} side>
        {draft && (
          <div className="space-y-3">
            {kind(draft)}
            <p className="text-sm text-muted">
              {t("rules.draft.origin")}: {origin(draft)}
              {draft.originProposalId && <Code className="ml-2">{draft.originProposalId}</Code>}
            </p>
            <Compare before={before(draft)} after={draft.action === "RETIRE" ? null : draft} />
            {space.editable && (
              <Button look="danger" aria-label={`${t("rules.draft.discard")}: ${draft.ruleId}`} onClick={() => discard(draft.ruleId)}>
                {t("rules.draft.discard")}
              </Button>
            )}
          </div>
        )}
      </Dialog>
    </>
  );
}
