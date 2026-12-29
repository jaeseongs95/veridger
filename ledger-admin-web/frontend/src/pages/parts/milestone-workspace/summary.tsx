// SPDX-License-Identifier: AGPL-3.0-or-later
// How far the milestone is from being closed, and the way to what to look at before the release; what is left of each kind stands on
// the tabs.
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Meter } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { TextLink } from "@/ui/text";
import { workspaceHref } from "../milestones/model";
import { ReleaseChecks } from "./checks";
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
    <Button look="ghost" aria-expanded={open} className="-mx-3 shrink-0 text-accent" onClick={() => setOpen(!open)}>
      {t(open ? "milestones.description.less" : "milestones.description.more")}
    </Button>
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

export function Summary() {
  const { milestone: m, tests, project } = useProps<WorkspaceProps>();
  // a phone keeps the summary low, so that the rows are on the first screen
  const phone = useKit().device === "phone";
  const open = m.status === "ACTIVE";
  const testsOnly = m.readinessState === "EMPTY" && tests.members > 0;
  const heading =
    m.status === "CLOSED"
      ? t("milestones.progress.closed", m.remaining)
      : m.status === "ARCHIVED"
        ? t("milestones.progress.archived", m.remaining)
        : testsOnly
          ? t("milestones.progress.testsOnly", tests.members)
          : m.readinessState === "EMPTY"
            ? t("milestones.progress.empty")
            : m.readinessState === "READY_TO_CLOSE"
              ? t("milestones.progress.ready")
              : t("milestones.progress.left", m.remaining);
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
        {m.readinessState === "EMPTY" && !testsOnly && open && <p className="text-sm text-muted">{t("milestones.progress.emptyHint")}</p>}
        {m.total > 0 && (
          <div className="flex items-center gap-3">
            <Meter done={m.done} total={m.total} className="min-w-0 flex-1" />
            <span className="shrink-0 text-xs text-muted tabular-nums">{t("milestones.doneLabel", m.done, m.total)}</span>
          </div>
        )}
        {m.closedUnverified > 0 && (
          // the kinds are what the number is made of, so they stand in its brackets
          <p className="flex flex-wrap items-center text-xs text-muted">
            <span>{t("milestones.unverified.short", m.closedUnverified)}</span>
            <span aria-hidden="true">(</span>
            {unverified.map((one, index) => (
              <span key={one.kind} className="flex items-center">
                {index > 0 && (
                  <span aria-hidden="true" className="px-1">
                    ·
                  </span>
                )}
                <TextLink href={workspaceHref(project, m.id, { kind: one.kind, view: "unverified" })} className="py-1 touch:py-3.5">
                  {t(`milestones.unverified.${one.kind}`, one.count)}
                </TextLink>
              </span>
            ))}
            <span aria-hidden="true">)</span>
          </p>
        )}
        {/* a phone puts the button last, so that the bar stays under the number it draws */}
        {phone && <ReleaseChecks />}
      </div>
    </div>
  );
}
