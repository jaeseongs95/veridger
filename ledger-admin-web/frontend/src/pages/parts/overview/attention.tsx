// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Empty, Section } from "@/ui/layout";
import { Code, None, Time } from "@/ui/text";
import type { OverviewProps } from "./types";

export function Attention() {
  const { console: counts, overview, projectNames, allProjectsToken, selectedAttentionKind: selected, selectedAttentionAllHref } = useProps<OverviewProps>();
  const { Records, touch } = useKit();
  const names = useNames();
  const { attentionItems: items, activeAttentionCounts: kinds, hygieneAnomalies: hygiene } = counts;
  if (items.length === 0 && kinds.length === 0) return <Empty title={t("overview.attention.none")} />;
  const address = (kind: string | null) => href("/", { project: overview.project ?? allProjectsToken, attentionKind: kind });
  const allProjects = overview.project === null;
  const anomalies = kinds.filter((one) => one.hygiene);
  const others = kinds.filter((one) => !one.hygiene);
  const chip = (one: (typeof kinds)[number]) => (
    <li key={one.kind}>
      <Link
        href={address(selected === one.kind ? null : one.kind)}
        preserveScroll
        aria-current={selected === one.kind ? "true" : undefined}
        className={cx("flex items-center gap-2 rounded-md border bg-surface px-3 text-sm hover:bg-hover aria-[current]:border-accent aria-[current]:bg-accent-soft aria-[current]:text-accent", touch ? "min-h-11" : "min-h-8")}
      >
        {label("attention", one.kind)}
        <strong className="tabular-nums">
          {one.count}
          {one.atLeast && "+"}
        </strong>
      </Link>
    </li>
  );
  return (
    <Section
      id="attention"
      title={t("overview.attention")}
      count={overview.moreAttention ? undefined : items.length}
      actions={
        overview.moreAttention && (
          <span className="text-sm text-muted" aria-live="polite">
            {t("overview.attention.rowCountPattern", `${items.length}+`)}
          </span>
        )
      }
    >
      {others.length > 0 && <ul className="flex flex-wrap gap-2">{others.map(chip)}</ul>}
      {anomalies.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <h3 id="attention-hygiene" className="text-sm text-muted">
            {t("overview.tile.hygiene")} <strong className="text-ink tabular-nums">{`${hygiene.count}${hygiene.atLeast ? "+" : ""}`}</strong>
          </h3>
          <ul aria-labelledby="attention-hygiene" className="flex flex-wrap gap-2">
            {anomalies.map(chip)}
          </ul>
        </div>
      )}
      {selected && (
        <div className="flex flex-wrap items-center gap-2">
          <p className="mr-auto text-sm">
            {t("overview.attention.showingFilter")} <strong>{label("attention", selected)}</strong>
          </p>
          <ButtonLink href={address(null)}>{t("overview.attention.showAllQueue")}</ButtonLink>
          {selectedAttentionAllHref && <ButtonLink href={selectedAttentionAllHref}>{t("overview.attention.openFullList")}</ButtonLink>}
        </div>
      )}
      <Records
        name="attention"
        label={t("overview.attention")}
        rows={items}
        rowKey={(item) => `${item.kind} ${item.id}`}
        href={(item) => recordHref(item.entity, item.id)}
        columns={[
          { key: "id", header: t("col.id"), cell: (item) => <Code className="text-muted">{item.id}</Code> },
          {
            key: "title",
            header: t("col.title"),
            main: true,
            cell: (item) => (
              <>
                <span className="mr-2 font-normal text-muted">{label("entity", item.entity)}</span>
                {item.title ?? item.id}
              </>
            ),
          },
          { key: "kind", header: t("col.kind"), hidden: !!selected, cell: (item) => label("attention", item.kind) },
          { key: "owner", header: t("common.owner"), desktopOnly: true, wideOnly: true, cell: (item) => (item.owner ? <span className="block max-w-32 truncate">{names.session(item.owner)}</span> : <None />) },
          { key: "updated", header: t("col.updated"), desktopOnly: true, wideOnly: true, cell: (item) => <Time at={item.updatedAt} className="text-muted" /> },
          { key: "project", header: t("col.project"), hidden: !allProjects, desktopOnly: true, cell: (item) => projectNames[item.projectId] ?? item.projectId },
        ]}
        item={(item) => ({
          title: item.title ?? item.id,
          subtitle: item.id,
          status: label("attention", item.kind),
          facts: [label("entity", item.entity), item.owner && names.session(item.owner), item.updatedAt && <Time key="updated" at={item.updatedAt} />, allProjects && (projectNames[item.projectId] ?? item.projectId)],
        })}
        empty={<Empty title={t("common.noRows")} />}
      />
      {overview.moreAttention && !selected && <p className="text-sm text-muted">{t("overview.attention.inlineNotice")}</p>}
    </Section>
  );
}
