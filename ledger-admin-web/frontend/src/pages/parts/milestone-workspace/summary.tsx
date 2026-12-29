// SPDX-License-Identifier: AGPL-3.0-or-later
// How far the milestone is from being closed, and the way to what to look at before the release; what is left of each kind stands on
// the tabs.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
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
  const whole = text.trim();
  if (!whole.includes("\n") && whole.length <= ONE_LINE[device]) return <p className="text-muted">{whole}</p>;
  return (
    <details className="group text-muted">
      <summary className="flex min-h-6 touch:min-h-11 list-none items-center gap-2 [&::-webkit-details-marker]:hidden">
        <span className="line-clamp-1 min-w-0 break-all group-open:hidden">{whole.split("\n", 1)[0]}</span>
        <span className="shrink-0 text-accent group-open:hidden">{t("milestones.description.more")}</span>
        <span className="hidden text-accent group-open:inline">{t("milestones.description.less")}</span>
      </summary>
      <Markdown text={whole} className="pt-2 text-ink" />
    </details>
  );
}

export function Summary() {
  const { milestone: m, tests, project } = useProps<WorkspaceProps>();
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
      <div className="space-y-2 rounded-lg border bg-surface p-4">
        <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
          <div className="flex flex-wrap items-baseline gap-x-2">
            <h2 className="text-xl font-semibold tabular-nums">{heading}</h2>
            {m.total > 0 && (
              <span className="text-sm text-muted">
                <span aria-hidden="true">· </span>
                {t("milestones.doneLabel", m.done, m.total)}
              </span>
            )}
          </div>
          <ReleaseChecks />
        </div>
        {m.readinessState === "EMPTY" && !testsOnly && open && <p className="text-sm text-muted">{t("milestones.progress.emptyHint")}</p>}
        {m.total > 0 && <Meter done={m.done} total={m.total} />}
        {m.closedUnverified > 0 && (
          <p className="flex flex-wrap items-center gap-x-3 text-xs text-muted">
            <span>{t("milestones.unverified.short", m.closedUnverified)}</span>
            {unverified.map((one) => (
              <TextLink key={one.kind} href={workspaceHref(project, m.id, { kind: one.kind, view: "unverified" })} className="py-1 touch:py-3.5">
                {t(`milestones.unverified.${one.kind}`, one.count)}
              </TextLink>
            ))}
          </p>
        )}
      </div>
    </div>
  );
}
