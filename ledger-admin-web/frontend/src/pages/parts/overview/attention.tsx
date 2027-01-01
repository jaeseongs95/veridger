// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronDown, List } from "lucide-react";
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { Disclosure, Empty, Section } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { Code, None, Time } from "@/ui/text";
import type { AttentionCount, OverviewProps } from "./types";
import { Link } from "@/ui/link";

/** The rows the overview shows of a queue; the list of a kind has the rest. */
const SHOWN = 10;

const amount = (count: number, atLeast: boolean) => `${count}${atLeast ? "+" : ""}`;

function KindChip({ address, current, name, count }: { address: string; current: boolean; name: ReactNode; count?: string }) {
  return (
    <li>
      <Link
        href={address}
        // the same page with other rows: the chip keeps the focus
        preserveState
        preserveScroll
        aria-current={current ? "true" : undefined}
        className="flex min-h-8 min-w-11 items-center justify-center gap-1.5 rounded-md border border-control bg-surface px-3 text-sm hover:bg-hover aria-[current]:border-accent aria-[current]:bg-accent-soft aria-[current]:font-medium aria-[current]:text-accent touch:min-h-11"
      >
        {name}
        {count && <span className="font-medium tabular-nums">{count}</span>}
      </Link>
    </li>
  );
}

/**
 * The queue as a whole and each of its kinds, as two named groups: what waits for someone, and the anomalies of the ledger. They
 * wrap, so that every kind is seen on every screen.
 */
function KindTabs({
  kinds,
  selected,
  address,
}: {
  kinds: AttentionCount[];
  selected: string | null;
  address: (kind: string | null) => string;
}) {
  const { console: counts } = useProps<OverviewProps>();
  const chip = (one: AttentionCount) => (
    <KindChip
      key={one.kind}
      address={address(one.kind)}
      current={selected === one.kind}
      name={label("attention", one.kind)}
      count={amount(one.count, one.atLeast)}
    />
  );
  const anomalies = kinds.filter((one) => one.hygiene);
  const group = "space-y-1 sm:flex sm:items-start sm:gap-3 sm:space-y-0";
  const name = "text-xs text-muted sm:flex sm:min-h-8 sm:w-28 sm:shrink-0 sm:items-center sm:gap-1.5 touch:sm:min-h-11";
  return (
    <nav aria-label={t("overview.attention.kinds")} className="space-y-2">
      <div className={group}>
        <h3 id="attention-work" className={name}>
          {t("overview.attention.work")}
        </h3>
        <ul aria-labelledby="attention-work" className="flex flex-wrap gap-2">
          {/* an item can be of several kinds, so the sum of the kinds is not the size of the queue: the whole has no number */}
          <KindChip address={address(null)} current={selected === null} name={t("overview.attention.all")} />
          {kinds.filter((one) => !one.hygiene).map(chip)}
        </ul>
      </div>
      {anomalies.length > 0 && (
        <div className={group}>
          <h3 id="attention-hygiene" className={name}>
            {t("overview.tile.hygiene")}{" "}
            <span className="shrink-0 tabular-nums">{amount(counts.hygieneAnomalies.count, counts.hygieneAnomalies.atLeast)}</span>
          </h3>
          <ul aria-labelledby="attention-hygiene" className="flex flex-wrap gap-2">
            {anomalies.map(chip)}
          </ul>
        </div>
      )}
    </nav>
  );
}

export function Attention() {
  const {
    console: counts,
    overview,
    projectNames,
    allProjectsToken,
    selectedAttentionKind: selected,
    selectedAttentionAllHref,
    attentionHrefs = {},
  } = useProps<OverviewProps>();
  const { Records, device } = useKit();
  const names = useNames();
  const { attentionItems: items, activeAttentionCounts: kinds } = counts;
  if (items.length === 0 && kinds.length === 0) return <Empty title={t("overview.attention.none")} />;
  const address = (kind: string | null) => href("/", { project: overview.project ?? allProjectsToken, attentionKind: kind });
  const allProjects = overview.project === null;
  const rows = items.slice(0, SHOWN);
  const cut = kinds.filter((one) => !selected || one.kind === selected).reduce((sum, one) => sum + one.count, 0) > rows.length;
  // a kind that every row has is said once above the list instead of on each of them
  const shared = rows.length > 1 && rows.every((item) => item.kind === rows[0]!.kind) ? rows[0]!.kind : null;
  // the server orders the queue by kind and then by number
  const order = [
    shared && !selected && t("overview.attention.allOf", label("attention", shared)),
    t(shared ? "overview.attention.order.id" : "overview.attention.order.kind"),
  ]
    .filter(Boolean)
    .join(" · ");
  const tabs = <KindTabs kinds={kinds} selected={selected} address={address} />;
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
          {/* no one list holds every kind, so the whole queue offers the full list of each */}
          {!selected && cut && Object.keys(attentionHrefs).length > 0 && (
            <Menu
              label={t("overview.attention.fullLists")}
              trigger={
                <Button icon={<List />}>
                  {t("overview.attention.fullLists")}
                  {/* it opens the choice of a list, not one list */}
                  <ChevronDown aria-hidden="true" className="size-4" />
                </Button>
              }
              actions={kinds.map(
                (one) =>
                  !!attentionHrefs[one.kind] && {
                    label: `${label("attention", one.kind)} ${amount(one.count, one.atLeast)}`,
                    href: attentionHrefs[one.kind],
                  },
              )}
            />
          )}
        </>
      }
    >
      {/* a phone keeps the kinds closed, so that the rows are on the first screen */}
      {device === "phone" ? (
        // closed again once a kind is chosen, so that its rows are on the first screen
        <Disclosure key={selected} title={`${t("overview.attention.kinds")}: ${selected ? label("attention", selected) : t("overview.attention.all")}`}>
          {tabs}
        </Disclosure>
      ) : (
        tabs
      )}
      {rows.length > 0 && <p className="text-sm text-muted">{order}</p>}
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
            cell: (item) => item.title ?? item.id,
          },
          {
            key: "kind",
            header: t("col.kind"),
            hidden: !!selected || !!shared,
            essential: true,
            cell: (item) => label("attention", item.kind),
          },
          // an upright tablet has room for both beside these short titles
          {
            key: "owner",
            header: t("common.owner"),
            desktopOnly: true,
            cell: (item) =>
              item.owner ? (
                <span className="block w-max max-w-32 whitespace-normal break-words">{names.session(item.owner)}</span>
              ) : (
                <None />
              ),
          },
          {
            key: "updated",
            header: t("col.updated"),
            essential: true,
            cell: (item) => <Time at={item.updatedAt} className="text-muted" />,
          },
          {
            key: "project",
            header: t("col.project"),
            hidden: !allProjects,
            desktopOnly: true,
            cell: (item) => projectNames[item.projectId] ?? item.projectId,
          },
        ]}
        item={(item) => ({
          title: item.title ?? item.id,
          subtitle: item.id,
          status: !selected && !shared && label("attention", item.kind),
          facts: [
            item.owner && names.session(item.owner),
            item.updatedAt && <Time key="updated" at={item.updatedAt} />,
            allProjects && (projectNames[item.projectId] ?? item.projectId),
          ],
        })}
        empty={<Empty title={t("common.noRows")} />}
      />
    </Section>
  );
}
