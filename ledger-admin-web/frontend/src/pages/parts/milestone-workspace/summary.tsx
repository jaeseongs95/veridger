// SPDX-License-Identifier: AGPL-3.0-or-later
// How far the milestone is from being closed, and the way to what to look at before the release; what is left of each kind stands on
// the tabs.
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useLimit } from "@/records/filters";
import { cx } from "@/ui/cx";
import { Markdown } from "@/ui/markdown";
import { TextToggle } from "@/ui/more";
import { TextLink } from "@/ui/text";
import { coverageHref, type Readiness, workspaceHref } from "../milestones/model";
import { MilestoneProgress } from "../milestones/progress";
import { ReleaseChecks } from "./checks";
import { ProgressTerms } from "./progress-terms";
import type { WorkspaceProps } from "./types";

/** About as many characters as one line of the device holds. */
const ONE_LINE = { phone: 24, tablet: 45, desktop: 100 };

function Description({ text }: { text: string }) {
  const { device } = useKit();
  const [open, setOpen] = useState(false);
  const whole = text.trim();
  if (!whole.includes("\n") && whole.length <= ONE_LINE[device]) return <p className="text-muted">{whole}</p>;
  // the way back stands under the opened text, where its reader is
  const toggle = (
    <TextToggle open={open} onClick={() => setOpen(!open)} className="shrink-0">
      {t(open ? "milestones.description.less" : "milestones.description.more")}
    </TextToggle>
  );
  if (open) {
    return (
      <div className="space-y-1">
        <Markdown text={whole} />
        {toggle}
      </div>
    );
  }
  return (
    <div className="flex items-center gap-4 text-muted">
      <p className="line-clamp-1 min-w-0 break-all">{whole.split("\n", 1)[0]}</p>
      {toggle}
    </div>
  );
}

/** What keeps the milestone from being closed, its items and its tests apart. */
function leftText(m: Readiness) {
  const items = m.reportedItems + m.unworkedItems;
  const unmet = m.testsTotal - m.testsPassed;
  if (items > 0 && unmet > 0) return t("milestones.left.both", items, unmet);
  return unmet > 0 ? t("milestones.left.tests", unmet) : t("milestones.left.items", items);
}

export function Summary() {
  const { milestone: m, tests, itemTests, project } = useProps<WorkspaceProps>();
  // a phone keeps the summary low, so that the rows are on the first screen
  const phone = useKit().device === "phone";
  const limit = useLimit();
  const open = m.status === "ACTIVE";
  const testsOnly = m.readinessState === "EMPTY" && tests.members > 0;
  const heading =
    m.status === "CLOSED"
      ? t("milestones.progress.closed", leftText(m))
      : m.status === "ARCHIVED"
        ? t("milestones.progress.archived", leftText(m))
        : testsOnly
          ? t("milestones.progress.testsOnly", tests.members)
          : m.readinessState === "EMPTY"
            ? t("milestones.progress.empty")
            : m.readinessState === "READY_TO_CLOSE"
              ? t("milestones.progress.ready")
              : m.remaining === 0 && m.uncheckedRecords > 0
                ? t("milestones.progress.unchecked", m.uncheckedRecords)
              : t("milestones.progress.left", leftText(m));
  const unverified = [
    { kind: "issue", count: m.unverifiedIssues },
    { kind: "task", count: m.unverifiedTasks },
    { kind: "spec", count: m.unverifiedSpecs },
  ].filter((one) => one.count > 0);
  return (
    <div className="space-y-2">
      {m.description && <Description text={m.description} />}
      <div className={cx("rounded-lg border bg-surface", phone ? "space-y-1 p-3" : "space-y-2 p-4")}>
        <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
          <h2 className={cx("font-semibold tabular-nums", phone ? "text-md" : "text-xl")}>{heading}</h2>
          {!phone && <ReleaseChecks />}
        </div>
        {m.uncheckedRecords > 0 && (
          <p>
            <TextLink href={coverageHref(project, m.name)} className="inline-flex min-h-6 items-center text-sm touch:min-h-11">
              {t("milestones.confirm.records", m.uncheckedRecords)}
            </TextLink>
          </p>
        )}
        {m.readinessState === "EMPTY" && !testsOnly && open && <p className="text-sm text-muted">{t("milestones.progress.emptyHint")}</p>}
        {(m.items > 0 || m.testsTotal > 0) && <MilestoneProgress m={m} excluded={false} itemTests={itemTests} className="text-sm" />}
        {m.closedUnverified > 0 && (
          // the kinds are what the number is made of, so they stand in its brackets
          <p className="flex flex-wrap items-center text-xs text-muted">
            <span>{t("milestones.excluded", m.closedUnverified)}</span>
            <span aria-hidden="true">(</span>
            {unverified.map((one, index) => (
              <span key={one.kind} className="flex items-center">
                {index > 0 && (
                  <span aria-hidden="true" className="px-1">
                    ·
                  </span>
                )}
                <TextLink inText href={workspaceHref(project, m.id, { kind: one.kind, view: "unverified", limit })} className="py-1 touch:py-3.5">
                  {t(`milestones.unverified.${one.kind}`, one.count)}
                </TextLink>
              </span>
            ))}
            <span aria-hidden="true">)</span>
          </p>
        )}
        {(m.items > 0 || m.testsTotal > 0) && <ProgressTerms milestone={m} />}
        {/* a phone puts the button last, so that the bar stays under the number it draws */}
        {phone && <ReleaseChecks />}
      </div>
    </div>
  );
}
