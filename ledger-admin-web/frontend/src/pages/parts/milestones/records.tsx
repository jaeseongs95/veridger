// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { cx } from "@/ui/cx";
import { MarkdownLine } from "@/ui/markdown";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { type Readiness, showsReadiness, workspaceHref } from "./model";
import { MilestoneBar } from "./progress";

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

/**
 * What is left of a milestone in one line: the kinds of items that are not zero, or else the tests not passed. With nothing left it is
 * the word of its state; the kinds say why one is not ready, so no word says that it is blocked.
 */
function Left({ m }: { m: Readiness }) {
  // not the tests without a pass here: one that passed in a later closed version keeps nothing open
  const unmet = m.testsUnmet;
  const parts = [
    m.unworkedItems > 0 && t("milestones.items.unworked", m.unworkedItems),
    m.reportedItems > 0 && t("milestones.items.reported", m.reportedItems),
    m.uncheckedRecords > 0 && t("milestones.left.records", m.uncheckedRecords),
  ].filter(Boolean);
  if (parts.length === 0 && unmet > 0) parts.push(t("milestones.left.unmet", unmet));
  // a list that cuts long values leaves this one whole
  if (parts.length > 0) return <span data-whole="">{parts.join(" · ")}</span>;
  const word = showsReadiness(m) && (
    <Status state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Status>
  );
  const excluded = m.readinessState === "READY_TO_CLOSE" && m.closedUnverified > 0;
  return (
    <span data-whole="" className="inline-flex items-center gap-1.5">
      {word}
      {word && excluded && <span aria-hidden="true">·</span>}
      {excluded && <span className={m.status === "ACTIVE" ? "text-warn" : undefined}>{t("milestones.excluded", m.closedUnverified)}</span>}
    </span>
  );
}

/** The bar and the verified of the counted items; all bars are of one length, so that the rows can be compared. */
function Progress({ m }: { m: Readiness }) {
  const counted = m.items - m.closedUnverified;
  if (counted <= 0) return null;
  return (
    <span className="inline-flex items-center gap-2 whitespace-nowrap tabular-nums">
      <MilestoneBar m={m} className="w-24 shrink-0" />
      {count(m.verifiedItems)}/{count(counted)}
    </span>
  );
}

/** The passed of all tests of a milestone, marked while not all have passed. */
function Tests({ m }: { m: Readiness }) {
  if (m.testsTotal === 0) return null;
  return (
    <span className={cx("relative tabular-nums", m.testsPassed < m.testsTotal ? "font-semibold" : "text-muted")}>
      <span aria-hidden="true">
        {count(m.testsPassed)}/{count(m.testsTotal)}
      </span>
      <span className="sr-only">{t("milestones.tests.all", m.testsTotal, m.testsPassed)}</span>
    </span>
  );
}

export function MilestoneRecords({ project, milestones, showStatus, selected, toggle, setAll, actions, empty }: Props) {
  const { Records } = useKit();
  const status = (m: Readiness) => <Status state={m.status}>{label("milestoneStatus", m.status)}</Status>;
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
            return (
              // one line on every table, so that the rows are equally tall
              <span className="block truncate">
                {m.name}
                {description && <span className="ml-3 font-normal text-muted">{description}</span>}
              </span>
            );
          },
        },
        ...(showStatus ? [{ key: "status", header: t("common.status"), essential: true, cell: status }] : []),
        { key: "left", header: t("milestones.col.left"), essential: true, cell: (m) => <Left m={m} /> },
        { key: "progress", header: t("milestones.col.progress"), cell: (m) => <Progress m={m} /> },
        // the tests give way before the progress
        { key: "tests", header: t("milestones.col.tests"), wideOnly: true, cell: (m) => <Tests m={m} /> },
      ]}
      item={(m) => ({
        title: <span className="block truncate">{m.name}</span>,
        // two lines of a fixed height, also where one has nothing to say, so that the cards are equally tall
        status: (
          <span className="block w-screen max-w-full">
            <span className="flex h-5 items-center gap-3 whitespace-nowrap">
              {showStatus && status(m)}
              <span className="min-w-0 truncate">
                <Left m={m} />
              </span>
            </span>
            <span className="flex h-5 items-center text-xs">
              <Progress m={m} />
            </span>
          </span>
        ),
      })}
      actions={actions}
      empty={empty}
    />
  );
}
