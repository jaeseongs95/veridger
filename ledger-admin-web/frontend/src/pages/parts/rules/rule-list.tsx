// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { chosenOf, useFilters } from "@/records/filters";
import { codeOptions, valueOptions } from "@/records/list";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Empty } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import type { Opened } from "./rule-dialog";
import { PhoneTitle } from "./text";
import type { Rule, Space, WorkProps } from "./types";

/** What the server narrows the rules by, shared by the filters and the list that they emptied. */
function useRuleNarrowing(path: string) {
  const { filter, levels, phases, roles, kinds } = useProps<WorkProps>();
  return {
    path,
    keep: { tab: "rules" },
    filters: [
      {
        type: "select" as const,
        name: "level",
        multiple: true,
        label: t("rules.field.level"),
        value: filter.level,
        options: valueOptions("ruleLevel", levels),
      },
      {
        type: "select" as const,
        name: "phase",
        multiple: true,
        label: t("rules.field.phase"),
        value: filter.phase,
        options: valueOptions("rulePhase", phases),
      },
      {
        type: "select" as const,
        name: "role",
        multiple: true,
        label: t("rules.field.role"),
        value: filter.role,
        options: valueOptions("ruleRole", roles),
      },
      {
        type: "select" as const,
        name: "kind",
        multiple: true,
        label: t("rules.field.kind"),
        value: filter.kind,
        options: codeOptions(kinds),
      },
    ],
  };
}

/** No rule to show; where the filters are the reason, the way back stands with it. */
export function NoRules({ path }: { path: string }) {
  const { narrowed, resetHref } = useFilters(useRuleNarrowing(path));
  return (
    <Empty title={t("rules.effective.empty")} action={narrowed && <ButtonLink href={resetHref}>{t("common.resetFilters")}</ButtonLink>} />
  );
}

/** The filters of the rules; `search` narrows the same list, so both stand in one row. */
export function RuleFilters({ space, search }: { space: Space; search?: ReactNode }) {
  const { filter } = useProps<WorkProps>();
  const { Filters, device } = useKit();
  const narrowing = useRuleNarrowing(space.path);
  const filters = <Filters {...narrowing} />;
  if (!search) return filters;
  // the box of the filters lends its parts to this row
  if (device !== "phone")
    return (
      <div className="flex flex-wrap items-center gap-2 [&>div]:contents">
        {search}
        {filters}
      </div>
    );
  // a phone names the chosen filters on a line of their own, which needs the whole width
  const narrowed = [filter.level, filter.phase, filter.role, filter.kind].some((chosen) => chosenOf(chosen).length > 0);
  return (
    <div className={cx(narrowed ? "space-y-2" : "flex items-start gap-2 [&>form]:min-w-0 [&>form]:flex-1")}>
      {search}
      <div className="shrink-0">{filters}</div>
    </div>
  );
}

export function RuleList({
  space,
  list,
  name,
  rules,
  overridden,
  show,
  empty,
}: {
  space: Space;
  list: string;
  name: string;
  rules: Rule[];
  overridden?: string[];
  show: (opened: Opened) => void;
  empty?: ReactNode;
}) {
  const { Records } = useKit();
  const names = useNames();
  const { shown, more } = useFew(rules);
  const phases = (rule: Rule) => rule.phases.map((phase) => label("rulePhase", phase)).join(", ");
  const title = (rule: Rule) => (
    <span title={rule.title}>
      <span className="mr-2">{rule.title}</span>
      {overridden?.includes(rule.ruleId) && <Badge tone="warn">{t("rules.overridden")}</Badge>}
    </span>
  );
  const editable = space.editable && rules.some((rule) => rule.setCode === space.ownSet);
  return (
    <div className="space-y-3">
      <Records
        name={list}
        paged
        label={name}
        rows={shown}
        rowKey={(rule) => rule.ruleId}
        onOpen={(rule) => show({ mode: "view", ruleId: rule.ruleId })}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "id", header: t("col.id"), cell: (rule) => <Code className="text-muted">{rule.ruleId}</Code> },
          {
            key: "level",
            header: t("rules.field.level"),
            essential: true,
            cell: (rule) => <span className={rule.level === "MUST" ? "font-medium" : undefined}>{label("ruleLevel", rule.level)}</span>,
          },
          {
            key: "phases",
            header: t("rules.field.phase"),
            cell: (rule) => <span className="block w-max max-w-40 whitespace-normal break-keep break-words">{phases(rule)}</span>,
          },
          { key: "role", header: t("rules.field.role"), cell: (rule) => label("ruleRole", rule.role) },
          { key: "kind", header: t("rules.field.kind"), desktopOnly: true, cell: (rule) => names.code("WORK_RULE_KIND", rule.kindCode) },
          { key: "version", header: t("rules.field.version"), desktopOnly: true, cell: (rule) => `v${rule.verNo}` },
        ]}
        item={(rule) => ({
          title: <PhoneTitle>{title(rule)}</PhoneTitle>,
          subtitle: rule.ruleId,
          facts: [label("ruleLevel", rule.level), phases(rule), label("ruleRole", rule.role)],
        })}
        actions={
          editable
            ? (rule) => [
                { label: t("common.edit"), onSelect: () => show({ mode: "change", ruleId: rule.ruleId }) },
                { label: t("rules.draft.retire"), danger: true, onSelect: () => show({ mode: "retire", ruleId: rule.ruleId }) },
              ]
            : undefined
        }
        empty={empty ?? <NoRules path={space.path} />}
      />
      {more}
    </div>
  );
}
