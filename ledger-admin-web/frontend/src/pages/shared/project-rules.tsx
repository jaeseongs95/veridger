// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { chosenOf } from "@/records/filters";
import { useConfirm } from "@/ui/confirm";
import { label, useNames } from "@/lib/labels";
import { Empty } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import { Badge } from "@/ui/status";
import { Button, ButtonLink } from "@/ui/button";
import { Code, TextLink } from "@/ui/text";
import { LinkedSets } from "../parts/rules/linked-sets";
import { type Ack, Acknowledgements, type Violation, type ViolationIssues, Violations } from "../parts/rules/project-records";
import { useNarrow } from "../parts/rules/narrow";
import { Proposals } from "../parts/rules/proposals";
import { Publish } from "../parts/rules/publish";
import { Revisions } from "../parts/rules/revisions";
import { type Opened, RuleDialog, useRuleDialog } from "../parts/rules/rule-dialog";
import { NoRules, RuleFilters, RuleList } from "../parts/rules/rule-list";
import { RuleTabs } from "../parts/rules/tabs";
import { shownSetName } from "../parts/rules/text";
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
  violationIssues: ViolationIssues;
  linkedSets: unknown[];
  linkSetForm?: unknown;
}

function RulesTab({ space, opened, show }: { space: Space; opened: Opened; show: (opened: Opened) => void }) {
  const { snapshot, ruleGroups, overriddenIds, linkSetForm, linkedSets } = useProps<Props>();
  const narrow = useNarrow(ruleGroups.flatMap((group) => group.rules), (rule) => `${rule.ruleId} ${rule.title}`);
  const found = new Set(narrow.shown.map((rule) => rule.ruleId));
  const groups = ruleGroups.map((group) => ({ ...group, rules: group.rules.filter((rule) => found.has(rule.ruleId)) })).filter((group) => group.rules.length > 0);
  const common = groups.filter((group) => group.allProjects && !group.projectOwned);
  const own = groups.filter((group) => group.projectOwned);
  const linked = groups.filter((group) => !group.allProjects && !group.projectOwned);
  const count = (part: typeof groups) => part.reduce((sum, group) => sum + group.rules.length, 0);
  const { filter } = useProps<Props>();
  // nothing is filtered out of a list that nothing narrows: it says that there is no rule yet, and where one comes from
  const filtered = [filter.level, filter.phase, filter.role, filter.kind].some((chosen) => chosenOf(chosen).length > 0);
  const none = narrow.none ?? (filtered ? <NoRules path={space.path} /> : <Empty title={t("rules.effective.none")} />);
  const noneOwn =
    narrow.none ??
    (filtered ? (
      none
    ) : (
      <Empty
        title={t("rules.effective.none")}
        action={
          <Button icon={<Plus />} onClick={() => show({ mode: "add" })}>
            {t("rules.effective.addFirst")}
          </Button>
        }
      />
    ));
  const noneShared = narrow.none ?? (filtered ? none : <Empty title={t("rules.effective.none")} action={<ButtonLink href="/rule-sets">{t("rules.set.openShared")}</ButtonLink>} />);
  // in each tab, so that a tab with nothing to narrow has neither the search nor the filters
  const bar = <RuleFilters space={space} search={narrow.search} />;
  const list = (part: typeof groups) =>
    part.map((group) => (
      <div key={group.setCode} className="space-y-2">
        {/* the tab names the set of the project; a shared set is named above its rules */}
        {!group.projectOwned && (
          <div className="flex min-h-8 flex-wrap items-center gap-2">
            <h3 className="font-semibold">{shownSetName(group.setName, group.allProjects)}</h3>
            <Code className="text-muted">{group.setCode}</Code>
            <Badge tone={group.allProjects ? "good" : "neutral"}>{t(group.allProjects ? "rules.set.allProjects" : "rules.set.shared")}</Badge>
            <ButtonLink look="ghost" className="ml-auto" href={`/rule-sets/${encodeURIComponent(group.setCode)}`}>
              {t("rules.set.openShared")}
            </ButtonLink>
          </div>
        )}
        <RuleList key={narrow.key} space={space} list="project-rules" name={shownSetName(group.setName, group.allProjects)} rules={group.rules} overridden={overriddenIds} show={show} />
      </div>
    ));
  // on a phone the search stands close to its list, so the first rule comes higher
  const tab = (content: ReactNode) => <div className="space-y-6 max-sm:space-y-2">{content}</div>;
  return (
    <>
      <Parts inside
        parts={[
          { key: "common", title: t("rules.group.common"), count: count(common), content: tab(<>{bar}{common.length > 0 ? list(common) : noneShared}</>) },
          { key: "project", title: t("rules.group.project"), count: count(own), content: tab(<>{bar}{own.length > 0 ? list(own) : noneOwn}</>) },
          {
            key: "linked",
            title: t("rules.group.linked"),
            count: linkedSets.length,
            // the form of a link that was refused opens from here, whichever tab is shown
            keep: !!linkSetForm,
            content: (
              <>
                <LinkedSets space={space} />
                {linkedSets.length > 0 && bar}
                {linked.length > 0 ? list(linked) : linkedSets.length > 0 && (filtered || narrow.narrowed) && none}
              </>
            ),
          },
        ]}
      />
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
          <Badge tone="neutral">{t("rules.summary.projectRev", snapshot.rulesRev)}</Badge>
          <Badge tone="neutral">{label("ruleEnforce", snapshot.rulesEnforce)}</Badge>
          <TextLink href="/projects" className="text-sm">
            {t("rules.enforce.change")}
          </TextLink>
        </>
      }
      primary={activeTab === "rules" ? { label: t("rules.draft.addTitle"), icon: <Plus />, onSelect: () => show({ mode: "add" }) } : undefined}
      tabs={<RuleTabs space={space} more={["acknowledgements", "violations"]} />}
    >
      {activeTab === "rules" && <RulesTab space={space} opened={opened} show={show} />}
      {activeTab === "publish" && <Publish space={space} current={snapshot.rules} ask={ask} delegated={props.hasLiveRulePublishGrant} />}
      {activeTab === "revisions" && <Revisions space={space} ask={ask} />}
      {activeTab === "proposals" && <Proposals space={space} />}
      {activeTab === "acknowledgements" && <Acknowledgements acks={props.acks} rulesRev={snapshot.rulesRev} />}
      {activeTab === "violations" && <Violations violations={props.violations} issues={props.violationIssues} rules={snapshot.rules} />}
      {dialog}
    </Page>
  );
}
