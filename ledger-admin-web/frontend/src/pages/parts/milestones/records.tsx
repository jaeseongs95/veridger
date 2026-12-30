// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { cx } from "@/ui/cx";
import { Meter } from "@/ui/layout";
import { MarkdownLine } from "@/ui/markdown";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { leftParts, type Readiness, workspaceHref } from "./model";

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
  // the kinds tell what is left of a milestone with open work, so no sum stands beside them; a word marks the others
  const readiness = (m: Readiness) => m.readinessState !== "BLOCKED" && <Status state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Status>;
  const unverified = (m: Readiness) => m.closedUnverified > 0 && t("milestones.unverified.short", m.closedUnverified);
  // one column says what is left, the same on a tablet and a desktop, in two lines that never break: the bar with the kinds
  // that are left, and below it the numbers that the bar draws
  const left = (m: Readiness) => (
    <span className="block py-1 whitespace-nowrap">
      <span className="flex items-center gap-2">
        {m.total > 0 && <Meter done={m.done} total={m.total} className="w-24 shrink-0 @max-3xl:w-14" />}
        {readiness(m)}
        {m.remaining > 0 && <span>{leftParts(m).join(" · ")}</span>}
      </span>
      {(m.total > 0 || m.closedUnverified > 0) && (
        <span className="flex gap-1 text-xs text-muted">
          {m.total > 0 && <span>{t("milestones.doneLabel", m.done, m.total)}</span>}
          {m.total > 0 && m.closedUnverified > 0 && <span aria-hidden="true">·</span>}
          {/* the color of a warning is for the one that is about to be closed with them */}
          {m.closedUnverified > 0 && <span className={cx(m.readinessState === "READY_TO_CLOSE" && "text-warn")}>{unverified(m)}</span>}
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
                <span className="block whitespace-normal wrap-anywhere">{m.name}</span>
                {description && <span className="block text-xs font-normal whitespace-normal wrap-anywhere text-muted">{description}</span>}
              </>
            );
          },
        },
        ...(showStatus ? [{ key: "status", header: t("common.status"), essential: true, cell: status }] : []),
        { key: "left", header: t("milestones.col.left"), essential: true, cell: left },
      ]}
      item={(m) => ({
        // a long name in one word fills its line before it is cut
        title: <span className="wrap-anywhere">{m.name}</span>,
        status: showStatus ? status(m) : readiness(m),
        // one short text for each kind, so that each is read whole
        facts: [showStatus && readiness(m), ...(m.remaining > 0 ? leftParts(m) : []), unverified(m)],
      })}
      actions={actions}
      empty={empty}
    />
  );
}
