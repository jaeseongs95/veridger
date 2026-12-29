// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { cx } from "@/ui/cx";
import { Empty, Meter } from "@/ui/layout";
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
  actions: (m: Readiness) => (Action | false)[];
}

export function MilestoneRecords({ project, milestones, showStatus, selected, toggle, actions }: Props) {
  const { Records, device } = useKit();
  const desktop = device === "desktop";
  const status = (m: Readiness) => <Status state={m.status}>{label("milestoneStatus", m.status)}</Status>;
  // the kinds tell what is left of a milestone with open work, so no sum stands beside them; a word marks the others
  const readiness = (m: Readiness) => m.readinessState !== "BLOCKED" && <Status state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Status>;
  const unverified = (m: Readiness) => m.closedUnverified > 0 && t("milestones.unverified.short", m.closedUnverified);
  // one column says what is left: how far the milestone is, and below it of which kinds, the same on a tablet and a desktop
  const left = (m: Readiness) => (
    <span className="block py-1">
      <span className="flex items-center gap-2">
        {m.total > 0 && <Meter done={m.done} total={m.total} className="w-24 @max-3xl:w-14" />}
        {readiness(m)}
        {m.remaining > 0 && <span>{leftParts(m).join(" · ")}</span>}
      </span>
      {/* the color of a warning is for the one that is about to be closed with them */}
      {m.closedUnverified > 0 && <span className={cx("block text-xs", m.readinessState === "READY_TO_CLOSE" ? "text-warn" : "text-muted")}>{unverified(m)}</span>}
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
        // a long name in one word fills its line before it is cut
        title: <span className="break-all">{m.name}</span>,
        status: showStatus ? status(m) : readiness(m),
        // one short text for each kind, so that each is read whole
        facts: [showStatus && readiness(m), ...(m.remaining > 0 ? leftParts(m) : []), unverified(m)],
      })}
      actions={actions}
      empty={<Empty title={t("milestones.empty")} />}
    />
  );
}
