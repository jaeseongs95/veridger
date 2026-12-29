// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { type Ask, useConfirm } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { Empty, Section } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { ButtonLink } from "@/ui/button";
import { Code } from "@/ui/text";
import { Drafts } from "../parts/rules/drafts";
import { LinkedSets } from "../parts/rules/linked-sets";
import { type Ack, Acknowledgements, type Violation, Violations } from "../parts/rules/project-records";
import { Proposals } from "../parts/rules/proposals";
import { Publish } from "../parts/rules/publish";
import { Revisions } from "../parts/rules/revisions";
import { type Opened, RuleDialog, useRuleDialog } from "../parts/rules/rule-dialog";
import { RuleFilters, RuleList } from "../parts/rules/rule-list";
import { RuleTabs } from "../parts/rules/tabs";
import { type Rule, type Space, type WorkProps } from "../parts/rules/types";

interface Props extends WorkProps {
  project: { id: string };
  projectSet: { setCode: string };
  snapshot: { rulesRev: number; rulesEnforce: string; rules: Rule[] };
  ruleGroups: { setCode: string; setName: string; projectOwned: boolean; allProjects: boolean; rules: Rule[] }[];
  overriddenIds: string[];
  hasLiveRulePublishGrant: boolean;
  acks: Ack[];
  violations: Violation[];
}

function RulesTab({ space, ask, opened, show }: { space: Space; ask: Ask; opened: Opened; show: (opened: Opened) => void }) {
  const { drafts, snapshot, ruleGroups, overriddenIds } = useProps<Props>();
  const pending = <Drafts space={space} current={snapshot.rules} ask={ask} />;
  return (
    <>
      <RuleFilters space={space} />
      {drafts.length > 0 && pending}
      <Section title={t("rules.effective.title")}>
        {ruleGroups.length === 0 && <Empty title={t("rules.effective.empty")} />}
        {ruleGroups.map((group) => (
          <div key={group.setCode} className="space-y-2">
            <div className="flex min-h-8 flex-wrap items-center gap-2">
              <h3 className="font-semibold">{group.setName}</h3>
              <Code className="text-muted">{group.setCode}</Code>
              <Badge tone={group.projectOwned ? "info" : group.allProjects ? "good" : "neutral"}>
                {t(group.projectOwned ? "rules.set.projectOwned" : group.allProjects ? "rules.set.allProjects" : "rules.set.shared")}
              </Badge>
              {!group.projectOwned && (
                <ButtonLink look="ghost" className="ml-auto" href={`/rule-sets/${encodeURIComponent(group.setCode)}`}>
                  {t("rules.set.openShared")}
                </ButtonLink>
              )}
            </div>
            <RuleList space={space} name={group.setName} rules={group.rules} overridden={overriddenIds} show={show} />
          </div>
        ))}
      </Section>
      {drafts.length === 0 && pending}
      <LinkedSets space={space} />
      <RuleDialog space={space} rules={snapshot.rules} opened={opened} show={show} />
    </>
  );
}

export default function ProjectRulesPage() {
  const props = useProps<Props>();
  const { project, projectSet, snapshot, activeTab } = props;
  const { Page } = useKit();
  const names = useNames();
  const space: Space = { path: `/projects/${encodeURIComponent(project.id)}/rules`, ownSet: projectSet.setCode, editable: true, global: false };
  const { ask, dialog } = useConfirm();
  const [opened, show] = useRuleDialog();
  const name = names.project(project.id);
  return (
    <Page
      title={t("rules.title")}
      subtitle={name}
      back={{ href: "/projects", label: t("nav.projects") }}
      badges={
        <>
          <Badge tone="neutral">{t("rules.summary.rev", snapshot.rulesRev)}</Badge>
          <Badge tone="neutral">{label("ruleEnforce", snapshot.rulesEnforce)}</Badge>
          <Badge tone="neutral">{t("rules.summary.activeCount", snapshot.rules.length)}</Badge>
        </>
      }
      primary={activeTab === "rules" ? { label: t("rules.draft.addTitle"), icon: <Plus />, onSelect: () => show({ mode: "add" }) } : undefined}
      actions={[{ label: t("nav.rule-sets"), href: "/rule-sets" }]}
      tabs={<RuleTabs space={space} more={["acknowledgements", "violations"]} />}
    >
      {activeTab === "rules" && <RulesTab space={space} ask={ask} opened={opened} show={show} />}
      {activeTab === "publish" && <Publish space={space} current={snapshot.rules} delegated={props.hasLiveRulePublishGrant} />}
      {activeTab === "revisions" && <Revisions space={space} ask={ask} />}
      {activeTab === "proposals" && <Proposals space={space} />}
      {activeTab === "acknowledgements" && <Acknowledgements acks={props.acks} rulesRev={snapshot.rulesRev} />}
      {activeTab === "violations" && <Violations violations={props.violations} />}
      {dialog}
    </Page>
  );
}
