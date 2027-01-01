// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { asAsked } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { label, stateLabel, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { useLimit } from "@/records/filters";
import { EmptyList, type ListProps, valueOptions } from "@/records/list";
import { Dialog } from "@/ui/dialog";
import { Empty, Tabs } from "@/ui/layout";
import { TextToggle } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, None, Time } from "@/ui/text";
import { authorFilter } from "../parts/records/authors";
import { FoundTarget } from "../parts/records/targets";

interface VerificationTarget {
  entity: string;
  id: string;
  title: string | null;
  found: boolean;
}

interface Row {
  kind: string;
  at: string;
  id: string | null;
  historyId: number | null;
  result: string | null;
  retracted: boolean;
  actor: string;
  items: number;
  passed: number;
  failed: number;
  notApplicable: number;
  evidence: number;
  targets: VerificationTarget[];
  toState: string | null;
  reason: string | null;
}

interface Filters {
  project: string | null;
  show: string | null;
  targetKind: string[] | null;
  target: string | null;
  actor: string[] | null;
  period: string | null;
  latest: boolean | null;
}

interface Props extends ListProps<Row, Filters> {
  counts: { passed: number; failed: number; waived: number; retracted: number };
  targetKinds: string[];
  projectNames: Record<string, string>;
  narrowed: boolean;
  listHref: string;
  /** Who recorded or waived a verification of the project, for the filter. */
  authors?: string[];
}

const isWaiver = (row: Row) => row.kind === "waiver";
const rowTitle = (row: Row) => row.targets[0]?.title ?? row.targets[0]?.id ?? row.id ?? "";

function Result({ row }: { row: Row }) {
  return (
    <span className="inline-flex items-center gap-2">
      {isWaiver(row) ? (
        <Status state="WAIVED">{t("verifications.show.WAIVED")}</Status>
      ) : (
        <Status state={row.result}>{label("verificationResult", row.result)}</Status>
      )}
      {row.retracted && <Status state="RETRACTED">{t("verification.retracted")}</Status>}
    </span>
  );
}

function RowDialog({ row, onClose }: { row: Row; onClose: () => void }) {
  const target = row.targets[0];
  return (
    <Dialog
      open
      onClose={onClose}
      title={isWaiver(row) ? t("verifications.waiver") : t("verifications.targets.modalTitle")}
      description={
        isWaiver(row) && target
          ? t("verifications.waiver.to", stateLabel(target.entity, row.toState))
          : t("verifications.targets.modalMeta", row.targets.length)
      }
    >
      <div className="space-y-4">
        {isWaiver(row) && <p className="break-words whitespace-pre-wrap">{row.reason}</p>}
        <ul className="space-y-2">
          {row.targets.map((one) => (
            <li key={`${one.entity}${one.id}`}>
              <FoundTarget target={one} />
              {one.title && <p className="text-sm text-muted">{one.title}</p>}
            </li>
          ))}
        </ul>
      </div>
    </Dialog>
  );
}

/** The first target and how many more there are, without links. */
const targetsOf = ({ targets: [first, ...others] }: Row): string =>
  [first?.id, others.length > 0 && t("verifications.targets.more", others.length)].filter(Boolean).join(" ");

export default function VerificationsPage() {
  const props = useProps<Props>();
  const { filter, page, paging, counts } = props;
  const { Page, Filters, Records, Pager, touch } = useKit();
  const names = useNames();
  const limit = useLimit();
  const [open, setOpen] = useState<Row | null>(null);
  const tabHref = (show: string | null) =>
    href("/verifications", { ...asAsked("/verifications", { project: filter.project, period: filter.period, latest: filter.latest, limit }), show });
  const tabs = [
    { show: null, text: t("common.any"), count: undefined },
    { show: "PASS", text: t("verifications.show.PASS"), count: counts.passed },
    { show: "FAIL", text: t("verifications.show.FAIL"), count: counts.failed },
    { show: "WAIVED", text: t("verifications.show.WAIVED"), count: counts.waived },
    { show: "RETRACTED", text: t("verifications.show.RETRACTED"), count: counts.retracted },
    // a kind without a record has no tab, unless it is the one that is open
  ].filter((tab) => tab.count !== 0 || filter.show === tab.show);
  return (
    <Page
      title={t("nav.verifications")}
      // the order is fixed, so the page says it rather than offering a sort
      description={t("verifications.order")}
      tabs={
        <Tabs
          label={t("verifications.show")}
          tabs={tabs.map((tab) => ({
            label: tab.text,
            count: tab.count,
            href: tabHref(tab.show),
            current: (filter.show || null) === tab.show,
          }))}
        />
      }
    >
      <Filters
        path="/verifications"
        keep={{ project: filter.project, show: filter.show }}
        filters={[
          {
            type: "select",
            name: "targetKind",
            multiple: true,
            label: t("verifications.targetKind"),
            value: filter.targetKind,
            options: valueOptions("entity", props.targetKinds),
          },
          {
            type: "select",
            name: "period",
            label: t("verifications.period"),
            value: filter.period === "all" ? "all" : "recent",
            required: true,
            options: [
              { value: "recent", label: t("verifications.period.recent") },
              { value: "all", label: t("verifications.period.all") },
            ],
          },
          { type: "text", name: "target", label: t("verifications.targetId"), value: filter.target },
          authorFilter("actor", t("verifications.actor"), filter.actor, props.authors ?? [], names.session),
          { type: "check", name: "latest", label: t("verifications.latest"), value: filter.latest === true },
        ]}
      />
      <Records
        name="verifications"
        paged
        label={t("verifications.title")}
        rows={page.items}
        rowKey={(row) => row.id ?? `waiver-${row.historyId}`}
        href={(row) => (row.id ? href(`/verifications/${encodeURIComponent(row.id)}`, { from: props.listHref }) : null)}
        onOpen={setOpen}
        columns={[
          { key: "id", header: t("col.id"), cell: (row) => (row.id ? <Code className="text-muted">{row.id}</Code> : <None />) },
          { key: "title", header: t("col.title"), main: true, cell: (row) => rowTitle(row) },
          { key: "result", header: t("verifications.result"), essential: true, cell: (row) => <Result row={row} /> },
          {
            key: "targets",
            header: t("verifications.targets"),
            cell: (row) => (
              // one line, so that the rows keep one height; where the list is narrow, "and more" goes below the first target
              <span className="inline-flex items-center gap-x-2 whitespace-nowrap @max-3xl:flex-col @max-3xl:items-start">
                {row.targets[0] && <FoundTarget target={row.targets[0]} />}
                {row.targets.length > 1 && (
                  <TextToggle
                    className={touch ? "@max-3xl:-my-1" : undefined}
                    aria-haspopup="dialog"
                    title={t("verifications.targets.showAll", row.targets.length)}
                    onClick={() => setOpen(row)}
                  >
                    {t("verifications.targets.more", row.targets.length - 1)}
                  </TextToggle>
                )}
              </span>
            ),
          },
          {
            key: "checks",
            largeOnly: true,
            header: t("verifications.checks"),
            desktopOnly: true,
            cell: (row) =>
              isWaiver(row) ? (
                <None />
              ) : (
                <span className="inline-flex items-center gap-2">
                  {t("verifications.checks.summary", row.passed, row.items)}
                  {row.failed > 0 && <Status tone="bad">{t("verifications.checks.failed", row.failed)}</Status>}
                  {row.notApplicable > 0 && <span className="text-muted">{t("verifications.checks.na", row.notApplicable)}</span>}
                </span>
              ),
          },
          {
            key: "at",
            header: t("verifications.at"),
            essential: true,
            wrap: true,
            cell: (row) => <Time at={row.at} className="text-muted" />,
          },
          {
            key: "actor",
            header: t("verifications.actor"),
            desktopOnly: true,
            cell: (row) => <span className="block w-max max-w-40 whitespace-normal break-words">{names.session(row.actor, row.at)}</span>,
          },
          {
            key: "evidence",
            header: t("verifications.evidence"),
            align: "end",
            desktopOnly: true,
            cell: (row) => (isWaiver(row) ? <None /> : row.evidence),
          },
        ]}
        item={(row) => ({
          title: rowTitle(row),
          subtitle: row.id ?? t("verifications.waiver"),
          status: <Result row={row} />,
          facts: [targetsOf(row), names.session(row.actor, row.at), <Time key="at" at={row.at} />],
        })}
        empty={
          props.narrowed ? (
            <EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />
          ) : (
            <Empty title={t("verifications.empty")} />
          )
        }
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
      {open && <RowDialog row={open} onClose={() => setOpen(null)} />}
    </Page>
  );
}
