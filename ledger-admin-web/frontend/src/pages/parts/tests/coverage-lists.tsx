// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { label, stateLabel } from "@/lib/labels";
import { href, type Query } from "@/lib/links";
import { RecordLink } from "@/records/item/sections";
import { Meter } from "@/ui/layout";
import { Badge, Status, toneOf } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { type Entry, type OfKind, type Row, STANDINGS } from "./coverage-types";
import { LastResultLine } from "./last-result";

type Address = (query: Query) => string;

/** The address of the coverage of the chosen project and milestone, narrowed to a kind, a standing or a list. */
export const coverageAddress = (project: string | null, milestone: string | null): Address => (query) => href("/coverage", { project, milestone, ...query });

const Count = ({ to, children }: { to: string; children: React.ReactNode }) => (
  <TextLink href={to} className="inline-flex min-h-6 touch:min-h-11 items-center gap-1.5 tabular-nums">
    {children}
  </TextLink>
);

/** Every kind with how many of its records stand how; each count opens what it counts. */
export function Kinds({ kinds, address }: { kinds: OfKind[]; address: Address }) {
  return (
    <ul className="divide-y rounded-lg border bg-surface">
      {kinds.map((of) => {
        const kind = of.kind.toLowerCase();
        const confirmed = (of.counts.CONFIRMED ?? 0) + (of.counts.CONFIRMED_UNSPLIT ?? 0);
        return (
          <li key={of.kind} className="space-y-2 px-4 py-3">
            <div className="flex items-center justify-between gap-4">
              <TextLink href={address({ kind })} className="font-semibold">
                {label("entity", kind)}
              </TextLink>
              <span className="text-sm text-muted tabular-nums">{t("coverage.confirmed", confirmed, of.rows.length)}</span>
            </div>
            <Meter done={confirmed} total={of.rows.length} />
            <p className="flex flex-wrap gap-x-5 gap-y-1">
              {STANDINGS.filter((standing) => (of.counts[standing] ?? 0) > 0).map((standing) => (
                <Count key={standing} to={address({ kind, standing })}>
                  <Status tone={toneOf(standing)}>{label("coverageStanding", standing)}</Status>
                  {of.counts[standing]}
                </Count>
              ))}
              {of.leftOut > 0 && (
                <Count to={address({ kind, list: "LEFT_OUT" })}>
                  {t("coverage.col.leftOut")} {of.leftOut}
                </Count>
              )}
              {of.returnedResults > 0 && (
                <Count to={address({ kind, list: "RETURNED_RESULTS" })}>
                  {t("coverage.col.returned")} {of.returnedResults}
                </Count>
              )}
            </p>
          </li>
        );
      })}
    </ul>
  );
}

/** What one count is made of. */
export function Entries({ entries }: { entries: Entry[] }) {
  if (entries.length === 0) return <p className="text-muted">{t("coverage.list.none")}</p>;
  return (
    <ul className="divide-y rounded-lg border bg-surface">
      {entries.map((entry, index) => (
        <li key={index} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-4 py-2.5">
          <RecordLink entity={entry.entity} id={entry.record} />
          {entry.caseId && <RecordLink entity="test_case" id={entry.caseId} />}
          {entry.last && <LastResultLine last={entry.last} />}
          {entry.text && <span>{entry.text}</span>}
          {entry.state && <Badge>{stateLabel(entry.entity, entry.state)}</Badge>}
        </li>
      ))}
    </ul>
  );
}

const rank = (row: Row) => STANDINGS.indexOf(row.standing);

function Record({ row, address }: { row: Row; address: Address }) {
  const kind = row.kind.toLowerCase();
  const open = (list: string) => address({ kind, record: row.id, list });
  const why = [
    { count: row.itemsWithoutCase, key: "coverage.why.items", list: "ITEMS_WITHOUT_CASE" },
    { count: row.recheck, key: "coverage.why.recheck", list: "RECHECK" },
    { count: row.droppedItems, key: "coverage.why.dropped", list: "DROPPED_ITEMS" },
  ];
  return (
    <li className="space-y-1 px-4 py-3">
      <p className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <Status state={row.standing} className="w-32">
          {label("coverageStanding", row.standing)}
        </Status>
        <span className="min-w-0 flex-1 basis-60 font-medium">{row.title}</span>
        <RecordLink entity={kind} id={row.id} />
      </p>
      <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm">
        <Count to={open("CASES")}>
          {t("coverage.col.cases")} {row.cases}
        </Count>
        {row.casesLeftOut > 0 && <Count to={open("CASES_LEFT_OUT")}>{t("coverage.cases.leftOut", row.casesLeftOut)}</Count>}
        {row.returnedResults > 0 && <Count to={open("RETURNED_RESULTS")}>{t("coverage.cases.returned", row.returnedResults)}</Count>}
        {why.map(
          (one) =>
            one.count > 0 && (
              <Count key={one.list} to={open(one.list)}>
                {t(one.key, one.count)}
              </Count>
            ),
        )}
        {row.regression === false && <span className="text-muted">{t("coverage.why.noRegression")}</span>}
        {row.waiverReason !== null && <span className="text-muted">{t("coverage.why.waived", row.waiverReason)}</span>}
      </p>
    </li>
  );
}

/** The records, the ones that need work first. */
export function Rows({ rows, address }: { rows: Row[]; address: Address }) {
  if (rows.length === 0) return <p className="text-muted">{t("coverage.rows.none")}</p>;
  return (
    <ul className="divide-y rounded-lg border bg-surface">
      {[...rows].sort((a, b) => rank(a) - rank(b)).map((row) => (
        <Record key={`${row.kind}${row.id}`} row={row} address={address} />
      ))}
    </ul>
  );
}
