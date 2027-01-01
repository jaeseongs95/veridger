// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { asAsked } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { label, stateLabel } from "@/lib/labels";
import { href, type Query, recordHref } from "@/lib/links";
import type { ProjectChoice } from "@/lib/types";
import { RecordLink } from "@/records/item/references";
import { Dialog } from "@/ui/dialog";
import { Disclosure, Meter, Section } from "@/ui/layout";
import { PageRows, PART_ROWS, useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Status, toneOf } from "@/ui/status";
import { Code, None, TextLink } from "@/ui/text";
import { type Entry, type OfKind, type Row, STANDINGS } from "./coverage-types";
import { LastResultLine } from "./last-result";

type Address = (query: Query) => string;

/** The address of the coverage of the chosen project and milestone, narrowed to a kind, a standing or a list. */
export const coverageAddress = (project: string | null, milestone: string | null): Address => (query) => href("/coverage", { ...asAsked("/coverage", { project, milestone }), ...query });

const Count = ({ to, children, away }: { to: string; children: ReactNode; /** Leads to another page. */ away?: boolean }) => (
  <TextLink href={to} samePage={!away} className="inline-flex min-h-6 touch:min-h-11 items-center gap-1.5 tabular-nums">
    {children}
  </TextLink>
);

/** How many records of one kind stand how; each count opens what it counts. */
function Summary({ of, address }: { of: OfKind; address: Address }) {
  const kind = of.kind.toLowerCase();
  const confirmed = (of.counts.CONFIRMED ?? 0) + (of.counts.CONFIRMED_UNSPLIT ?? 0);
  return (
    <Section quiet title={t("coverage.counts")}>
      <div className="space-y-1.5">
        <div className="flex flex-wrap items-center justify-between gap-x-3 text-sm">
          <span className="font-semibold">{label("entity", kind)}</span>
          <span className="text-muted tabular-nums">{t("coverage.confirmed", confirmed, of.rows.length)}</span>
        </div>
        <Meter done={confirmed} total={of.rows.length} />
        <p className="flex flex-wrap gap-x-4 gap-y-1 text-sm">
          {STANDINGS.filter((standing) => (of.counts[standing] ?? 0) > 0).map((standing) => (
            <Count key={standing} to={address({ kind, standing })}>
              <Status tone={toneOf(standing)}>{label("coverageStanding", standing)}</Status>
              {of.counts[standing]}
            </Count>
          ))}
          {of.leftOut > 0 && <Count to={address({ kind, list: "LEFT_OUT" })}>{t("coverage.leftOut.count", of.leftOut)}</Count>}
          {of.returnedResults > 0 && (
            <Count to={address({ kind, list: "RETURNED_RESULTS" })}>
              {t("coverage.col.returned")} {of.returnedResults}
            </Count>
          )}
        </p>
        {of.leftOut > 0 && (
          <Disclosure plain title={t("coverage.leftOut.title")}>
            <p className="max-w-[72ch] text-sm text-muted">{t("coverage.leftOut.help")}</p>
          </Disclosure>
        )}
      </div>
    </Section>
  );
}

/** What one count is made of. */
export function Entries({ entries }: { entries: Entry[] }) {
  const { shown, more } = useFew(entries);
  if (entries.length === 0) return <p className="text-muted">{t("coverage.list.none")}</p>;
  return (
    <>
      <ul className="divide-y rounded-lg border bg-surface">
        {shown.map((entry, index) => (
          <li key={index} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-4 py-2.5">
            <RecordLink entity={entry.entity} id={entry.record} />
            {entry.caseId && <RecordLink entity="test_case" id={entry.caseId} />}
            {entry.last && <LastResultLine last={entry.last} />}
            {entry.text && <span>{entry.text}</span>}
            {entry.state && <Badge>{stateLabel(entry.entity, entry.state)}</Badge>}
          </li>
        ))}
      </ul>
      {more}
    </>
  );
}

const rank = (row: Row) => STANDINGS.indexOf(row.standing);

/** Why a record stands as it does: its counts, each of which opens its list. */
function Why({ row, address }: { row: Row; address: Address }) {
  const { choice } = useProps<{ choice: ProjectChoice }>();
  const kind = row.kind.toLowerCase();
  const open = (list: string) => address({ kind, record: row.id, list });
  const why = [
    { count: row.itemsWithoutCase, key: "coverage.why.items", list: "ITEMS_WITHOUT_CASE" },
    { count: row.recheck, key: "coverage.why.recheck", list: "RECHECK" },
    { count: row.droppedItems, key: "coverage.why.dropped", list: "DROPPED_ITEMS" },
  ];
  return (
    <p className="flex flex-wrap items-center gap-x-4 gap-y-1">
      {row.cases > 0 ? (
        <Count to={open("CASES")}>
          {t("coverage.col.cases")} {row.cases}
        </Count>
      ) : (
        <>
          {/* the next step instead of a count of none that opens an empty list; a standing of no case says the rest */}
          {row.standing !== "NO_CASE" && <span className="text-muted">{t("coverage.why.noCase")}</span>}
          <Count away to={href("/tests/new", { project: choice.selected })}>{t("coverage.why.addCase")}</Count>
        </>
      )}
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
      {row.regression === false && row.cases > 0 && <span className="text-muted">{t("coverage.why.noRegression")}</span>}
      {row.waiverReason !== null && <span className="break-words text-muted">{t("coverage.why.waived", row.waiverReason)}</span>}
    </p>
  );
}

const Standing = ({ row }: { row: Row }) => <Status state={row.standing}>{label("coverageStanding", row.standing)}</Status>;

function Grid({ rows, address }: { rows: Row[]; address: Address }) {
  const { Records } = useKit();
  const { listing } = useProps<{ listing: string | null }>();
  const [opened, setOpened] = useState<string | null>(null);
  // the list behind a count takes the place of the popup of its record
  if (listing && opened !== null) setOpened(null);
  const row = rows.find((one) => one.id === opened);
  const page = row ? recordHref(row.kind.toLowerCase(), row.id) : null;
  if (rows.length === 0) return <p className="text-muted">{t("coverage.rows.none")}</p>;
  return (
    <>
      <Records
        name="coverage-rows"
        label={t("coverage.rows")}
        rows={rows}
        rowKey={(one) => `${one.kind}${one.id}`}
        onOpen={(one) => setOpened(one.id)}
        columns={[
          { key: "standing", header: t("common.status"), essential: true, cell: (one) => <Standing row={one} /> },
          { key: "id", header: t("col.id"), cell: (one) => <Code>{one.id}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
          // the standing of a record without a case says so already
          { key: "cases", header: t("coverage.col.cases"), align: "end", cell: (one) => one.cases || <None /> },
        ]}
        // one line of the title keeps a row of a phone to two lines; the popup of the row has all of it
        item={(one) => ({ title: <span className="line-clamp-1">{one.title}</span>, subtitle: one.id, status: <Standing row={one} />, facts: one.cases > 0 ? [`${t("coverage.col.cases")} ${one.cases}`] : [] })}
        empty={null}
      />
      <Dialog open={row !== undefined} onClose={() => setOpened(null)} title={row ? `${label("entity", row.kind.toLowerCase())} ${row.id}` : ""}>
        {row && (
          <div className="space-y-3">
            <p className="wrap-anywhere">{row.title}</p>
            <p className="flex flex-wrap items-center gap-x-3 gap-y-1">
              <Standing row={row} />
              {/* work rules, purposes and observed cases are counted outside the milestones and have no page of their own */}
              {page && <TextLink href={page}>{t("coverage.openRecord", label("entity", row.kind.toLowerCase()))}</TextLink>}
            </p>
            <Why row={row} address={address} />
          </div>
        )}
      </Dialog>
    </>
  );
}

/** The records of each kind under its counts, the ones that need work first; the tabs are the one place that chooses a kind. */
export function Rows({ kinds, rows, address }: { kinds: OfKind[]; rows: Row[]; address: Address }) {
  const { standing, withoutRegression } = useProps<{ standing: string | null; withoutRegression: boolean }>();
  if (kinds.length === 0) return <p className="text-muted">{t("coverage.rows.none")}</p>;
  const sorted = [...rows].sort((a, b) => rank(a) - rank(b));
  const listed = kinds.filter((of) => rows.some((row) => row.kind === of.kind));
  return (
    <Parts inside
      parts={(listed.length > 0 ? [...listed] : [...kinds])
        .sort((a, b) => a.kind.localeCompare(b.kind))
        .map((of) => ({
          key: of.kind.toLowerCase(),
          title: label("entity", of.kind.toLowerCase()),
          // its own spacing: with one kind alone there is no tab around it to give one
          content: (
            <div className="space-y-6">
              <Summary of={of} address={address} />
              {/* fewer rows than a page of its own: the counts and the pager stay within about a screen */}
              <PageRows value={PART_ROWS}>
                {/* another narrowing starts at the first page of the rows again */}
                <Grid key={`${standing}/${withoutRegression}`} rows={sorted.filter((row) => row.kind === of.kind)} address={address} />
              </PageRows>
            </div>
          ),
        }))}
    />
  );
}
