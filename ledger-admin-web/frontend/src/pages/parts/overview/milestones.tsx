// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Meter, Section } from "@/ui/layout";
import { Status } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { type Readiness, workspaceHref } from "../milestones/model";
import type { OverviewProps } from "./types";

function Card({ m, project }: { m: Readiness; project: string | null }) {
  const left = [
    { kind: "issue", key: "milestones.left.issues", count: m.openIssues },
    { kind: "task", key: "milestones.left.tasks", count: m.openTasks },
    { kind: "spec", key: "milestones.left.specs", count: m.openSpecs },
    { kind: "test_case", key: "milestones.left.tests", count: m.testsUnmet },
  ].filter((one) => one.count > 0);
  return (
    <li className="space-y-2 rounded-lg border bg-surface p-4">
      <div className="flex items-start gap-3">
        <div className="min-w-0 flex-1">
          <TextLink href={workspaceHref(project, m.id)} className="inline-block min-w-11 max-w-full text-md font-semibold">
            {/* a long name stops at its second line, so that the cards of a row stay about as tall as each other */}
            <span title={m.name} className="line-clamp-2 wrap-anywhere">
              {m.name}
            </span>
          </TextLink>
        </div>
        <Status state={m.readinessState} className="shrink-0 text-sm whitespace-nowrap">
          {m.readinessState === "BLOCKED" ? t("milestones.remaining", m.remaining) : label("milestoneReadiness", m.readinessState)}
        </Status>
      </div>
      {m.total === 0 ? (
        <p className="text-muted">{t("milestones.progress.empty")}</p>
      ) : (
        <div className="space-y-1">
          <Meter done={m.done} total={m.total} />
          <p className="text-sm text-muted">{t("milestones.doneLabel", m.done, m.total)}</p>
        </div>
      )}
      {left.length > 0 && (
        <ul className="flex flex-wrap text-sm">
          {left.map((one, index) => (
            <li key={one.kind} className="flex items-center">
              {index > 0 && (
                <span aria-hidden="true" className="px-2 text-muted">
                  ·
                </span>
              )}
              <TextLink href={workspaceHref(project, m.id, { kind: one.kind })} className="inline-flex min-h-6 touch:min-h-11 items-center tabular-nums">
                {t(one.key, one.count)}
              </TextLink>
            </li>
          ))}
        </ul>
      )}
    </li>
  );
}

export function ActiveMilestones({ className }: { className?: string }) {
  const { milestoneReadiness, hiddenMilestoneCount, overview } = useProps<OverviewProps>();
  if (milestoneReadiness.length === 0) return null;
  return (
    <Section
      title={t("overview.milestones")}
      actions={
        <>
          {hiddenMilestoneCount > 0 && <span className="text-sm text-muted">{t("overview.milestones.hidden", hiddenMilestoneCount)}</span>}
          <ButtonLink href={href("/milestones", { project: overview.project })}>{t("overview.milestones.all")}</ButtonLink>
        </>
      }
    >
      <ul className={cx("grid gap-3", className)}>
        {milestoneReadiness.map((m) => (
          <Card key={m.id} m={m} project={overview.project} />
        ))}
      </ul>
    </Section>
  );
}
