// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { TextLink, Time } from "@/ui/text";
import { RetireRule, RuleEditor } from "./draft-form";
import { RuleContent, shownSetName } from "./text";
import type { Rule, Space, WorkProps } from "./types";

export type Opened = { mode: "add" } | { mode: "view" | "change" | "retire"; ruleId: string } | null;

/** One dialog for everything about a rule, so none opens above another. A refused form opens it again. */
export function useRuleDialog() {
  const { addDraft, changeDraft, retireDraft } = useProps<WorkProps>();
  return useState<Opened>(() => {
    if (addDraft) return { mode: "add" };
    if (changeDraft?.ruleId) return { mode: "change", ruleId: changeDraft.ruleId };
    if (retireDraft?.ruleId) return { mode: "retire", ruleId: retireDraft.ruleId };
    return null;
  });
}

function View({ space, rule, show }: { space: Space; rule: Rule; show: (opened: Opened) => void }) {
  const names = useNames();
  const { ruleGroups } = useProps<{ ruleGroups?: { setCode: string; setName: string; allProjects: boolean }[] }>();
  const own = rule.setCode === space.ownSet;
  const group = ruleGroups?.find((one) => one.setCode === rule.setCode);
  return (
    <div className="space-y-5">
      <RuleContent
        rule={rule}
        bare
        extra={[
          [t("item.createdBy"), names.session(rule.createdBy, rule.createdAt)],
          [t("col.created"), <Time key="created" at={rule.createdAt} full />],
        ]}
      />
      {own && space.editable && (
        <DialogFooter>
          <Button look="danger" onClick={() => show({ mode: "retire", ruleId: rule.ruleId })}>
            {t("rules.draft.retire")}
          </Button>
          <Button onClick={() => show({ mode: "change", ruleId: rule.ruleId })}>{t("common.edit")}</Button>
        </DialogFooter>
      )}
      {!own && (
        <p className="text-sm text-muted">
          {t("rules.set.editInSharedHint")} <TextLink inText href={`/rule-sets/${encodeURIComponent(rule.setCode)}`}>{group ? shownSetName(group.setName, group.allProjects) : rule.setCode}</TextLink>
        </p>
      )}
    </div>
  );
}

export function RuleDialog({ space, rules, opened, show }: { space: Space; rules: Rule[]; opened: Opened; show: (opened: Opened) => void }) {
  const { addDraft, changeDraft, retireDraft } = useProps<WorkProps>();
  const rule = opened && opened.mode !== "add" ? rules.find((one) => one.ruleId === opened.ruleId) : undefined;
  const close = () => show(null);
  const title =
    opened?.mode === "add"
      ? t("rules.draft.addTitle")
      : opened?.mode === "change"
        ? `${t("common.edit")}: ${rule?.title ?? ""}`
        : opened?.mode === "retire"
          ? `${t("rules.draft.retire")}: ${rule?.title ?? ""}`
          : (rule?.title ?? "");
  const description = rule && (opened?.mode === "view" ? `${rule.ruleId} v${rule.verNo}` : rule.ruleId);
  return (
    <Dialog open={opened?.mode === "add" || !!rule} onClose={close} title={title} description={description} side wide>
      {opened?.mode === "add" && <RuleEditor space={space} rules={rules} sent={addDraft} onSaved={close} />}
      {opened?.mode === "view" && rule && <View space={space} rule={rule} show={show} />}
      {opened?.mode === "change" && rule && <RuleEditor key={rule.ruleId} space={space} rules={rules} rule={rule} sent={changeDraft?.ruleId === rule.ruleId ? changeDraft : undefined} onSaved={close} />}
      {opened?.mode === "retire" && rule && <RetireRule key={rule.ruleId} space={space} rule={rule} sent={retireDraft?.ruleId === rule.ruleId ? retireDraft : undefined} onSaved={close} />}
    </Dialog>
  );
}
