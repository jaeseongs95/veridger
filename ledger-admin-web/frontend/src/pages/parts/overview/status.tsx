// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { type LabelKind, label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Parts } from "@/ui/parts";
import { Status, type Tone } from "@/ui/status";
import type { OverviewProps } from "./types";

interface Bucket {
  value: string;
  name: string;
  count: number;
  tone?: Tone;
}

/** The counts per value of one field, each leading to its list. */
function Buckets({ title, path, param, buckets }: { title: string; path: string; param: string; buckets: Bucket[] }) {
  const { overview } = useProps<OverviewProps>();
  const { touch } = useKit();
  return (
    <div className="space-y-2">
      <h3 className="text-sm text-muted">{title}</h3>
      <ul aria-label={title} className="flex flex-wrap gap-2">
        {buckets.map((one) => (
          <li key={one.value}>
            <Link
              href={href(path, { project: overview.project, [param]: one.value })}
              className={cx("flex items-center gap-2 rounded-md border bg-surface px-3 text-sm hover:bg-hover", touch ? "min-h-11" : "min-h-8")}
            >
              <Status state={one.value} tone={one.tone}>
                {one.name}
              </Status>
              <strong className="tabular-nums">{one.count}</strong>
            </Link>
          </li>
        ))}
      </ul>
    </div>
  );
}

/** The three sums, then the issues, specifications and tasks one at a time. */
export function StatusCounts() {
  const { overview, console: counts } = useProps<OverviewProps>();
  const names = useNames();
  const of = (kind: LabelKind, map: Record<string, number>): Bucket[] => Object.entries(map).map(([value, count]) => ({ value, count, name: label(kind, value) }));
  const severity: Bucket[] = Object.entries(counts.nonZeroIssuesBySeverity).map(([value, count]) => ({
    value,
    count,
    name: names.code("ISSUE_SEVERITY", value),
    tone: value === "P1" ? "bad" : value === "P2" ? "warn" : "neutral",
  }));
  const groups = [
    { key: "issues", title: t("overview.kpi.issues"), path: "/issues", param: "status", total: overview.stats.issues, buckets: of("issueStatus", counts.nonZeroIssuesByStatus), severity },
    { key: "specs", title: t("overview.kpi.specs"), path: "/specs", param: "status", total: overview.stats.specs, buckets: of("specStatus", counts.nonZeroSpecsByStatus) },
    { key: "tasks", title: t("overview.kpi.tasks"), path: "/tasks", param: "state", total: overview.stats.tasks, buckets: of("taskState", counts.nonZeroTasksByState) },
  ];
  const sums: [string, number][] = [
    [t("overview.tile.needsVerification"), counts.needsVerification],
    [t("overview.tile.blocked"), counts.blockedDisputed],
    [t("overview.tile.activeWork"), counts.activeWork],
  ];
  return (
    <div className="space-y-4">
      <dl className="flex flex-wrap gap-x-5 gap-y-1 text-sm">
        {sums.map(([name, count]) => (
          <div key={name} className="flex gap-1.5">
            <dt className="text-muted">{name}</dt>
            <dd className="font-medium tabular-nums">{count}</dd>
          </div>
        ))}
      </dl>
      <Parts
        inside
        parts={groups.map((group) => ({
          key: group.key,
          title: group.title,
          count: group.total,
          content: (
            <>
              {group.buckets.length === 0 ? <p className="text-sm text-muted">{t("overview.emptyChart")}</p> : <Buckets title={t("common.status")} path={group.path} param={group.param} buckets={group.buckets} />}
              {group.severity && group.severity.length > 0 && <Buckets title={t("common.severity")} path={group.path} param="severity" buckets={group.severity} />}
              <ButtonLink href={href(group.path, { project: overview.project })}>{t("overview.stats.open", group.title)}</ButtonLink>
            </>
          ),
        }))}
      />
    </div>
  );
}
