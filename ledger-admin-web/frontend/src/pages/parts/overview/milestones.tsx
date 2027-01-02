// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Section } from "@/ui/layout";
import { Status } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { type Readiness, coverageHref, showsReadiness, workspaceHref } from "../milestones/model";
import { MilestoneProgress } from "../milestones/progress";
import type { OverviewProps } from "./types";

/** How many milestones a compact overview shows; the list has the rest. */
const FEW = 3;

/** A word for a milestone without open work. One with open work says how far it is under its name. */
function State({ m }: { m: Readiness }) {
  if (!showsReadiness(m)) return null;
  return (
    <Status state={m.readinessState} className="shrink-0 text-sm whitespace-nowrap">
      {label("milestoneReadiness", m.readinessState)}
    </Status>
  );
}

function Card({ m, project, compact }: { m: Readiness; project: string | null; compact: boolean }) {
  return (
    <li className={cx("rounded-lg border bg-surface", compact ? "space-y-1 px-3 py-2" : "space-y-2 p-4")}>
      <div className={cx("flex flex-wrap gap-3", compact ? "items-center" : "items-start")}>
        <div className="min-w-0 flex-1 basis-40">
          <TextLink
            href={workspaceHref(project, m.id)}
            className={cx("inline-block max-w-full min-w-11 font-semibold", compact ? "py-1 touch:py-3" : "text-md")}
          >
            {/* a long name stops at its second line, so that the cards of a row stay about as tall as each other */}
            <span title={m.name} className={cx("wrap-anywhere", compact ? "line-clamp-1" : "line-clamp-2")}>
              {m.name}
            </span>
          </TextLink>
        </div>
        <State m={m} />
      </div>
      {m.items === 0 && m.testsTotal === 0 ? (
        !compact && <p className="text-muted">{t("milestones.progress.empty")}</p>
      ) : (
        <MilestoneProgress m={m} className={compact ? "text-xs" : "text-sm"} />
      )}
      {!compact && m.uncheckedRecords > 0 && (
        <TextLink href={coverageHref(project, m.name)} className="inline-flex min-h-6 items-center text-sm tabular-nums touch:min-h-11">
          {t("milestones.left.records", m.uncheckedRecords)}
        </TextLink>
      )}
    </li>
  );
}

export function ActiveMilestones({ className, compact = false }: { className?: string; compact?: boolean }) {
  const { milestoneReadiness, hiddenMilestoneCount, overview } = useProps<OverviewProps>();
  if (milestoneReadiness.length === 0) return null;
  const shown = compact ? milestoneReadiness.slice(0, FEW) : milestoneReadiness;
  const hidden = hiddenMilestoneCount + milestoneReadiness.length - shown.length;
  return (
    <Section
      title={t("overview.milestones")}
      actions={
        <>
          {hidden > 0 && <span className="text-sm text-muted">{t("overview.milestones.hidden", hidden)}</span>}
          <ButtonLink href={href("/milestones", { project: overview.project })}>{t("overview.milestones.all")}</ButtonLink>
        </>
      }
    >
      <ul className={cx("grid", compact ? "gap-2" : "gap-3", className)}>
        {shown.map((m) => (
          <Card key={m.id} m={m} project={overview.project} compact={compact} />
        ))}
      </ul>
    </Section>
  );
}
