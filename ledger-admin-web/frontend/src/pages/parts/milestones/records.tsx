// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Empty, Meter } from "@/ui/layout";
import { MarkdownLine } from "@/ui/markdown";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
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
  // every milestone with open work has something left, so that is told without a color; a dot marks only the one that can be closed
  const readiness = (m: Readiness) =>
    m.readinessState === "BLOCKED" ? <span className="whitespace-nowrap">{t("milestones.remaining", m.remaining)}</span> : <Status state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Status>;
  const unverified = (m: Readiness) => m.closedUnverified > 0 && t("milestones.unverified.short", m.closedUnverified);
  // one column says what is left: how far the milestone is, and below it of which kinds, the same on a tablet and a desktop
  const left = (m: Readiness) => (
    <span className="block py-1">
      <span className="flex items-center gap-2">
        {m.total > 0 && <Meter done={m.done} total={m.total} className="w-24 @max-3xl:w-14" />}
        {readiness(m)}
      </span>
      {(m.remaining > 0 || m.closedUnverified > 0) && (
        <span className="flex flex-wrap gap-x-3 text-xs text-muted">
          {m.remaining > 0 && <span>{leftText(m)}</span>}
          {m.closedUnverified > 0 && <span className="text-warn">{unverified(m)}</span>}
        </span>
      )}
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
        { key: "left", header: t("milestones.col.left"), wrap: true, cell: left },
      ]}
      item={(m) => ({
        title: m.name,
        status: readiness(m),
        facts: [showStatus && label("milestoneStatus", m.status), m.remaining > 0 && leftText(m), unverified(m)],
      })}
      actions={actions}
      empty={<Empty title={t("milestones.empty")} />}
    />
  );
}
