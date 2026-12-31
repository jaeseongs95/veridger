// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { MarkdownLine } from "@/ui/markdown";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { type Readiness, workspaceHref } from "./model";
import { MilestoneProgress } from "./progress";

interface Props {
  project: string;
  milestones: Readiness[];
  /** The list mixes states, so each row names its own. */
  showStatus: boolean;
  selected: ReadonlySet<string | number>;
  toggle: (id: string | number) => void;
  setAll: (ids: (string | number)[], on: boolean) => void;
  actions: (m: Readiness) => (Action | false)[];
  /** Why there is no row. */
  empty: ReactNode;
}

export function MilestoneRecords({ project, milestones, showStatus, selected, toggle, setAll, actions, empty }: Props) {
  const { Records, device } = useKit();
  const desktop = device === "desktop";
  const status = (m: Readiness) => <Status state={m.status}>{label("milestoneStatus", m.status)}</Status>;
  // a word names the state; the kinds that are left stand beside it, so no sum does
  const readiness = (m: Readiness) =>
    m.status !== "ARCHIVED" && <Status state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Status>;
  const unchecked = (m: Readiness) => m.uncheckedRecords > 0 && t("milestones.left.records", m.uncheckedRecords);
  // one column says how far it is, the same on a tablet and a desktop: the state and the records not checked, and below them the
  // progress with its numbers
  const progress = (m: Readiness) => (
    <span className="block w-max max-w-96 py-1 whitespace-normal @max-3xl:max-w-64">
      <span className="flex flex-wrap items-center gap-x-2">
        {readiness(m)}
        {unchecked(m)}
      </span>
      <MilestoneProgress m={m} className="text-xs" />
    </span>
  );
  return (
    <Records
      name="milestones"
      label={t("nav.milestones")}
      rows={milestones}
      rowKey={(m) => m.id}
      href={(m) => workspaceHref(project, m.id)}
      selection={{ selected, toggle, setAll, name: (m) => t("milestones.selectRow", m.name) }}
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
                <span className="block whitespace-normal break-words">{m.name}</span>
                {description && <span className="block text-xs font-normal whitespace-normal break-words text-muted">{description}</span>}
              </>
            );
          },
        },
        ...(showStatus ? [{ key: "status", header: t("common.status"), essential: true, cell: status }] : []),
        { key: "progress", header: t("milestones.col.progress"), essential: true, cell: progress },
      ]}
      item={(m) => ({
        // a long name in one word fills its line before it is cut
        title: <span className="wrap-anywhere">{m.name}</span>,
        status: showStatus ? status(m) : readiness(m),
        facts: [showStatus && readiness(m), unchecked(m), <MilestoneProgress key="progress" m={m} />],
      })}
      actions={actions}
      empty={empty}
    />
  );
}
