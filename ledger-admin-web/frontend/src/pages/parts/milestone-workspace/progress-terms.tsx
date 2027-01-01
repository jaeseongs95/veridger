// SPDX-License-Identifier: AGPL-3.0-or-later
// The progress of each kind of item, and what the words of the progress mean.
import { useKit } from "@/devices/kit";
import { count } from "@/lib/format";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Disclosure } from "@/ui/layout";
import type { Readiness } from "../milestones/model";

interface KindProgress {
  kind: string;
  verified: number;
  reported: number;
  unworked: number;
  excluded: number;
}

const byKind = (m: Readiness): KindProgress[] =>
  [
    { kind: "issue", total: m.totalIssues, open: m.openIssues, reported: m.reportedIssues, excluded: m.unverifiedIssues },
    { kind: "task", total: m.totalTasks, open: m.openTasks, reported: m.reportedTasks, excluded: m.unverifiedTasks },
    { kind: "spec", total: m.totalSpecs, open: m.openSpecs, reported: m.reportedSpecs, excluded: m.unverifiedSpecs },
  ]
    .filter((one) => one.total > 0)
    .map(({ kind, total, open, reported, excluded }) => ({
      kind,
      verified: total - open - excluded,
      reported,
      unworked: open - reported,
      excluded,
    }));

export function ProgressTerms({ milestone }: { milestone: Readiness }) {
  const { Records } = useKit();
  const name = (one: KindProgress) => label("entity", one.kind);
  const columns = [
    ["verified", "milestones.state.verified"],
    ["reported", "milestones.state.reported"],
    ["unworked", "milestones.state.unworked"],
    ["excluded", "milestones.state.excluded"],
  ] as const;
  return (
    <Disclosure plain title={t("milestones.terms")}>
      <div className="space-y-2">
        <p className="max-w-[72ch] text-sm text-muted">{t("milestones.terms.itemTests")}</p>
        <p className="max-w-[72ch] text-sm text-muted">{t("milestones.terms.allTests")}</p>
        <Records
          name="milestone-kinds"
          plain
          label={t("milestones.terms.byKind")}
          rows={byKind(milestone)}
          rowKey={(one) => one.kind}
          columns={[
            { key: "kind", header: t("col.kind"), main: true, cell: name },
            ...columns.map(([key, header]) => ({
              key,
              header: t(header),
              align: "end" as const,
              essential: true,
              cell: (one: KindProgress) => count(one[key]),
            })),
          ]}
          item={(one) => ({ title: name(one), facts: columns.map(([key, header]) => `${t(header)} ${count(one[key])}`) })}
          empty={null}
        />
      </div>
    </Disclosure>
  );
}
