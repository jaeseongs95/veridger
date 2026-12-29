// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useConfirm } from "@/ui/confirm";
import { label } from "@/lib/labels";
import { Dialog } from "@/ui/dialog";
import { Section } from "@/ui/layout";
import { Names } from "@/ui/more";
import { Badge } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { useNarrow } from "../parts/rules/narrow";
import { Proposals } from "../parts/rules/proposals";
import { Publish } from "../parts/rules/publish";
import { Revisions } from "../parts/rules/revisions";
import { type Opened, RuleDialog, useRuleDialog } from "../parts/rules/rule-dialog";
import { RuleFilters, RuleList } from "../parts/rules/rule-list";
import { RenameForm, type SetProps, ToggleForm } from "../parts/rules/set-settings";
import { RuleTabs } from "../parts/rules/tabs";
import { type Rule, type Space } from "../parts/rules/types";

type Props = SetProps & { rules: Rule[] };

function RulesTab({ space, opened, show }: { space: Space; opened: Opened; show: (opened: Opened) => void }) {
  const { rules } = useProps<Props>();
  const narrow = useNarrow(rules, (rule) => `${rule.ruleId} ${rule.title}`);
  return (
    <>
      <div className="space-y-2">
        {narrow.bar}
        <RuleFilters space={space} />
      </div>
      <Section title={t("rules.published.title")} count={rules.length}>
        <RuleList key={narrow.key} space={space} list="rule-set-rules" name={t("rules.published.title")} rules={narrow.shown} show={show} empty={narrow.none} />
      </Section>
      <RuleDialog space={space} rules={rules} opened={opened} show={show} />
    </>
  );
}

export default function RuleSetPage() {
  const props = useProps<Props>();
  const { ruleSet, activeTab, rules, linkedProjects, projectNames, settingsRefused, toggleReason, togglePreview } = props;
  const { Page } = useKit();
  const space: Space = { path: `/rule-sets/${encodeURIComponent(ruleSet.setCode)}`, ownSet: ruleSet.setCode, editable: ruleSet.state === "ACTIVE", global: ruleSet.allProjects };
  const { ask, dialog } = useConfirm();
  const [opened, show] = useRuleDialog();
  const [setting, setSetting] = useState<"rename" | "toggle" | null>(settingsRefused ? (toggleReason === undefined ? "rename" : "toggle") : null);
  const close = () => setSetting(null);
  const toggleTitle = t(ruleSet.allProjects ? "rules.sets.disableGlobalTitle" : "rules.sets.enableGlobalTitle");
  return (
    <Page
      title={ruleSet.name}
      subtitle={ruleSet.setCode}
      back={{ href: "/rule-sets", label: t("nav.rule-sets") }}
      badges={
        <>
          <Badge state={ruleSet.state} tone={ruleSet.state === "ACTIVE" ? "good" : undefined}>{label("ruleSetState", ruleSet.state)}</Badge>
          {ruleSet.allProjects && <Badge tone="good">{t("rules.set.allProjects")}</Badge>}
          <Badge tone="neutral">{t("rules.summary.rev", ruleSet.latestRevNo ?? 0)}</Badge>
        </>
      }
      primary={space.editable && activeTab === "rules" ? { label: t("rules.draft.addTitle"), icon: <Plus />, onSelect: () => show({ mode: "add" }) } : undefined}
      actions={[
        space.editable && { label: t("rules.sets.renameBtn"), onSelect: () => setSetting("rename") },
        space.editable && !!togglePreview && { label: toggleTitle, onSelect: () => setSetting("toggle") },
      ]}
      tabs={<RuleTabs space={space} />}
    >
      {space.editable && !ruleSet.allProjects && (
        <div className="flex flex-wrap gap-x-3 gap-y-1">
          <span className="text-muted">{t("rules.sets.linkedProjectsTitle")}</span>
          {linkedProjects.length === 0 && <span>{t("rules.sets.noLinkedProjects")}</span>}
          <Names
            items={linkedProjects.map((id) => (
              <TextLink key={id} href={`/projects/${encodeURIComponent(id)}/rules`}>
                {projectNames[id] ?? id}
              </TextLink>
            ))}
          />
        </div>
      )}
      {activeTab === "rules" && <RulesTab space={space} opened={opened} show={show} />}
      {activeTab === "publish" && <Publish space={space} current={rules} ask={ask} />}
      {activeTab === "revisions" && <Revisions space={space} ask={ask} />}
      {activeTab === "proposals" && <Proposals space={space} />}
      <Dialog open={setting === "rename"} onClose={close} title={t("rules.sets.renameBtn")}>
        <RenameForm space={space} onSaved={close} />
      </Dialog>
      <Dialog open={setting === "toggle"} onClose={close} title={toggleTitle}>
        <ToggleForm space={space} onSaved={close} />
      </Dialog>
      {dialog}
    </Page>
  );
}
