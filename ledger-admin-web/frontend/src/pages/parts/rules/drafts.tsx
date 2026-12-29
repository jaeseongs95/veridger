// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Ask } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { Button, ButtonLink } from "@/ui/button";
import { Card, Section } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import { Compare } from "./text";
import { type Rule, type Space, tabHref, type WorkProps } from "./types";

export function Drafts({ space, current, ask }: { space: Space; current: Rule[]; ask: Ask }) {
  const { drafts, draftRev, publishedRules } = useProps<WorkProps>();
  const names = useNames();
  const discard = (ruleId: string) =>
    ask({
      title: t("rules.draft.discardTitle"),
      body: t("rules.draft.discardConfirm", ruleId),
      submit: t("rules.draft.discardConfirmBtn"),
      action: `${space.path}/drafts/delete`,
      fields: { ruleId, expectedDraftRev: String(draftRev) },
    });
  return (
    <Section title={t("rules.draft.title")} count={drafts.length} actions={drafts.length > 0 && <ButtonLink href={tabHref(space, "publish")}>{t("rules.tab.publish")}</ButtonLink>}>
      {drafts.length === 0 && <p className="text-muted">{t("rules.draft.empty")}</p>}
      {drafts.map((draft) => (
        <Card key={draft.ruleId} className="space-y-3">
          <div className="flex flex-wrap items-center gap-2">
            <Badge tone={draft.action === "RETIRE" ? "bad" : "info"}>{label("ruleAction", draft.action)}</Badge>
            <h3 className="min-w-0 flex-1 basis-40 font-semibold">
              <Code className="mr-2 text-muted">{draft.ruleId}</Code>
              {draft.title}
            </h3>
            <Button aria-label={`${t("rules.draft.discard")}: ${draft.ruleId}`} onClick={() => discard(draft.ruleId)}>
              {t("rules.draft.discard")}
            </Button>
          </div>
          <p className="text-sm text-muted">
            {t("rules.draft.origin")}: {draft.originAuthor === null ? t("rules.draft.originOwner") : `${t("rules.draft.originProposal")} · ${names.session(draft.originAuthor)}`}
            {draft.originProposalId && <Code className="ml-2">{draft.originProposalId}</Code>}
          </p>
          <Compare before={current.find((rule) => rule.ruleId === draft.ruleId) ?? publishedRules[draft.ruleId]} after={draft.action === "RETIRE" ? null : draft} />
        </Card>
      ))}
    </Section>
  );
}
