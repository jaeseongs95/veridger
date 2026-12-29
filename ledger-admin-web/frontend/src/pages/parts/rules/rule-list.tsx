// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { codeOptions, valueOptions } from "@/records/list";
import { cx } from "@/ui/cx";
import { Empty } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import type { Opened } from "./rule-dialog";
import type { Rule, Space, WorkProps } from "./types";

export function RuleFilters({ space }: { space: Space }) {
  const { filter, levels, phases, roles, kinds } = useProps<WorkProps>();
  const { Filters } = useKit();
  return (
    <Filters
      path={space.path}
      keep={{ tab: "rules" }}
      filters={[
        { type: "select", name: "level", label: t("rules.field.level"), value: filter.level, options: valueOptions("ruleLevel", levels) },
        { type: "select", name: "phase", label: t("rules.field.phase"), value: filter.phase, options: valueOptions("rulePhase", phases) },
        { type: "select", name: "role", label: t("rules.field.role"), value: filter.role, options: valueOptions("ruleRole", roles) },
        { type: "select", name: "kind", label: t("rules.field.kind"), value: filter.kind, options: codeOptions(kinds) },
      ]}
    />
  );
}

export function RuleList({ space, name, rules, overridden, show }: { space: Space; name: string; rules: Rule[]; overridden?: string[]; show: (opened: Opened) => void }) {
  const { Records, touch } = useKit();
  const names = useNames();
  const phases = (rule: Rule) => rule.phases.map((phase) => label("rulePhase", phase)).join(", ");
  const title = (rule: Rule) => (
    <span className="flex min-w-0 items-center gap-2">
      <button type="button" aria-haspopup="dialog" onClick={() => show({ mode: "view", ruleId: rule.ruleId })} className={cx("min-w-0 text-left underline-offset-3 hover:underline", touch ? "min-h-11" : "min-h-6 truncate")}>
        {rule.title}
      </button>
      {overridden?.includes(rule.ruleId) && <Badge tone="warn">{t("rules.overridden")}</Badge>}
    </span>
  );
  const editable = space.editable && rules.some((rule) => rule.setCode === space.ownSet);
  return (
    <Records
      label={name}
      rows={rules}
      rowKey={(rule) => rule.ruleId}
      columns={[
        { key: "title", header: t("col.title"), main: true, cell: title },
        { key: "id", header: t("col.id"), cell: (rule) => <Code className="text-muted">{rule.ruleId}</Code> },
        { key: "level", header: t("rules.field.level"), cell: (rule) => <span className={rule.level === "MUST" ? "font-medium" : undefined}>{label("ruleLevel", rule.level)}</span> },
        { key: "phases", header: t("rules.field.phase"), cell: (rule) => <span className="block max-w-40 truncate" title={phases(rule)}>{phases(rule)}</span> },
        { key: "role", header: t("rules.field.role"), cell: (rule) => label("ruleRole", rule.role) },
        { key: "kind", header: t("rules.field.kind"), desktopOnly: true, cell: (rule) => names.code("WORK_RULE_KIND", rule.kindCode) },
        { key: "version", header: t("rules.revisions.rev"), desktopOnly: true, cell: (rule) => `v${rule.verNo}` },
      ]}
      item={(rule) => ({
        title: title(rule),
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
      empty={<Empty title={t("rules.effective.empty")} />}
    />
  );
}
