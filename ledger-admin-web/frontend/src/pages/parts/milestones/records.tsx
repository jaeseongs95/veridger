// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Empty, Meter } from "@/ui/layout";
import { MarkdownLine } from "@/ui/markdown";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { None } from "@/ui/text";
import { leftText, type Readiness, workspaceHref } from "./model";

interface Props {
  project: string;
  milestones: Readiness[];
  /** The list mixes states, so each row names its own. */
  showStatus: boolean;
  selected: ReadonlySet<string | number>;
  toggle: (id: string | number) => void;
  actions: (m: Readiness) => (Action | false)[];
}

export function MilestoneRecords({ project, milestones, showStatus, selected, toggle, actions }: Props) {
  const { Records, device } = useKit();
  const desktop = device === "desktop";
  const status = (m: Readiness) => <Status state={m.status}>{label("milestoneStatus", m.status)}</Status>;
  const readiness = (m: Readiness) => (
    <Status state={m.readinessState}>{m.readinessState === "BLOCKED" ? t("milestones.remaining", m.remaining) : label("milestoneReadiness", m.readinessState)}</Status>
  );
  const done = (m: Readiness) =>
    m.total === 0 ? (
      <None />
    ) : (
      <div className="flex items-center gap-2">
        <Meter done={m.done} total={m.total} className="w-24 @max-3xl:w-14" />
        <span className="text-muted tabular-nums">{t("milestones.doneOf", m.done, m.total)}</span>
        {desktop && m.closedUnverified > 0 && <span className="text-xs text-warn @max-5xl:hidden">{t("milestones.unverified.short", m.closedUnverified)}</span>}
      </div>
    );
  // one column says what is left: how ready the milestone is, and on a desktop of which kinds
  const left = (m: Readiness) => (
    <span className="inline-flex items-center gap-3">
      {readiness(m)}
      {desktop && m.remaining > 0 && <span className="text-muted @max-5xl:hidden">{leftText(m)}</span>}
    </span>
  );
  return (
    <Records
      name="milestones"
      label={t("nav.milestones")}
      rows={milestones}
      rowKey={(m) => m.id}
      href={(m) => workspaceHref(project, m.id)}
      selection={{ selected, toggle, name: (m) => t("milestones.selectRow", m.name) }}
      columns={[
        {
          key: "name",
          header: t("milestones.column"),
          main: true,
          cell: (m) => {
            const description = m.description?.trim() && <MarkdownLine text={m.description} />;
            return desktop ? (
              <>
                {m.name}
                {description && <span className="ml-3 font-normal text-muted">{description}</span>}
              </>
            ) : (
              <>
                <span className="block truncate">{m.name}</span>
                {description && <span className="block truncate text-xs font-normal text-muted">{description}</span>}
              </>
            );
          },
        },
        ...(showStatus ? [{ key: "status", header: t("common.status"), cell: status }] : []),
        { key: "done", header: t("milestones.col.done"), cell: done },
        { key: "left", header: t("milestones.col.left"), cell: left },
      ]}
      item={(m) => ({
        title: m.name,
        status: readiness(m),
        facts: [showStatus && label("milestoneStatus", m.status), m.total > 0 && t("milestones.doneOf", m.done, m.total), m.remaining > 0 && leftText(m), m.closedUnverified > 0 && t("milestones.unverified.short", m.closedUnverified)],
      })}
      actions={actions}
      empty={<Empty title={t("milestones.empty")} />}
    />
  );
}
