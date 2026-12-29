// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { type ReactNode, useEffect, useRef } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { Empty, Section } from "@/ui/layout";
import { Code, None, Time } from "@/ui/text";
import type { AttentionCount, OverviewProps } from "./types";

/** The rows the overview shows of a queue; the list of a kind has the rest. */
const SHOWN = 10;

const amount = (count: number, atLeast: boolean) => `${count}${atLeast ? "+" : ""}`;

function KindTab({ address, current, name, count }: { address: string; current: boolean; name: ReactNode; count: string }) {
  return (
    <li className="flex shrink-0">
      <Link
        href={address}
        preserveScroll
        aria-current={current ? "true" : undefined}
        className="-mb-px flex min-h-11 items-center gap-1.5 border-b-2 border-transparent px-1 text-sm whitespace-nowrap text-muted -outline-offset-2 hover:text-ink aria-[current]:border-accent aria-[current]:font-medium aria-[current]:text-accent touch:min-w-11 touch:justify-center"
      >
        {name}
        <span className="tabular-nums">{count}</span>
      </Link>
    </li>
  );
}

/** The queue as a whole and each of its kinds, in one row that scrolls where it does not fit; the anomalies of the ledger stand together under their name. */
function KindTabs({ kinds, selected, address }: { kinds: AttentionCount[]; selected: string | null; address: (kind: string | null) => string }) {
  const { console: counts } = useProps<OverviewProps>();
  const row = useRef<HTMLElement>(null);
  useEffect(() => {
    const tab = row.current?.querySelector<HTMLElement>("[aria-current]");
    if (row.current && tab) row.current.scrollLeft = tab.offsetLeft - (row.current.clientWidth - tab.offsetWidth) / 2;
  }, [selected]);
  const tab = (one: AttentionCount) => <KindTab key={one.kind} address={address(one.kind)} current={selected === one.kind} name={label("attention", one.kind)} count={amount(one.count, one.atLeast)} />;
  const anomalies = kinds.filter((one) => one.hygiene);
  const total = amount(
    kinds.reduce((sum, one) => sum + one.count, 0),
    kinds.some((one) => one.atLeast),
  );
  return (
    <nav ref={row} aria-label={t("overview.attention.kinds")} className="relative flex gap-4 overflow-x-auto border-b [scrollbar-width:thin] touch:[scrollbar-width:none]">
      <ul className="flex gap-4">
        <KindTab address={address(null)} current={selected === null} name={t("overview.attention.all")} count={total} />
        {kinds.filter((one) => !one.hygiene).map(tab)}
      </ul>
      {anomalies.length > 0 && (
        <div className="flex gap-4 border-l pl-4">
          <h3 id="attention-hygiene" className="flex shrink-0 items-center gap-1.5 text-xs whitespace-nowrap text-muted">
            {t("overview.tile.hygiene")}
            <span className="tabular-nums">{amount(counts.hygieneAnomalies.count, counts.hygieneAnomalies.atLeast)}</span>
          </h3>
          <ul aria-labelledby="attention-hygiene" className="flex gap-4">
            {anomalies.map(tab)}
          </ul>
        </div>
      )}
    </nav>
  );
}

export function Attention() {
  const { console: counts, overview, projectNames, allProjectsToken, selectedAttentionKind: selected, selectedAttentionAllHref } = useProps<OverviewProps>();
  const { Records } = useKit();
  const names = useNames();
  const { attentionItems: items, activeAttentionCounts: kinds } = counts;
  if (items.length === 0 && kinds.length === 0) return <Empty title={t("overview.attention.none")} />;
  const address = (kind: string | null) => href("/", { project: overview.project ?? allProjectsToken, attentionKind: kind });
  const allProjects = overview.project === null;
  const rows = items.slice(0, SHOWN);
  const cut = kinds.filter((one) => !selected || one.kind === selected).reduce((sum, one) => sum + one.count, 0) > rows.length;
  return (
    <Section
      id="attention"
      title={t("overview.attention")}
      actions={
        <>
          {cut && (
            <span className="text-sm text-muted" aria-live="polite">
              {t("overview.attention.top", rows.length)}
            </span>
          )}
          {selectedAttentionAllHref && <ButtonLink href={selectedAttentionAllHref}>{t("overview.attention.openFullList")}</ButtonLink>}
        </>
      }
    >
      <KindTabs kinds={kinds} selected={selected} address={address} />
      <Records
        name="attention"
        label={t("overview.attention")}
        rows={rows}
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
    </Section>
  );
}
