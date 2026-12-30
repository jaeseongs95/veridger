// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import type { DateSort } from "@/lib/types";
import { createdColumn, EmptyList, type ListProps, NeedsProject, SortMenu, TimeFact, valueOptions } from "@/records/list";
import { Empty } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Code, TextLink, Time } from "@/ui/text";

interface Adr {
  id: string;
  title: string;
  status: string;
  decidedAt: string | null;
  supersededBy: string | null;
  createdAt: string;
}

interface Props extends ListProps<Adr, { q: string | null }> {
  statuses: string[];
  statusValid: string;
  statusAll: string;
  selectedStatus: string[];
  createdSort?: DateSort;
  decidedSort?: DateSort;
}

function Adrs() {
  const { choice, filter, page, paging, sizes, statuses, statusValid, statusAll, selectedStatus, hasFilters, resetHref, createdSort, decidedSort } = useProps<Props>();
  const { Filters, Records, Pager } = useKit();
  // the records in force or proposed are what a list shows without a status, so they do not count as narrowing it; the filter
  // still says that they are what it shows, or nobody would know that the others are left out
  const usual = selectedStatus.length === 1 && selectedStatus[0] === statusValid;
  const status = selectedStatus.map((one) => (one === statusValid || one === statusAll ? one : one.toUpperCase()));
  const state = (adr: Adr) => <Status state={adr.status}>{label("adrStatus", adr.status)}</Status>;
  const successor = (adr: Adr) =>
    adr.supersededBy !== null && (
      <TextLink href={recordHref("adr", adr.supersededBy) ?? ""} className="font-mono text-sm">
        <span aria-hidden="true">→ {adr.supersededBy}</span>
        <span className="sr-only">{t("adrs.supersededBy", adr.supersededBy)}</span>
      </TextLink>
    );
  return (
    <>
      <Filters
        path="/adrs"
        keep={{ project: choice.selected }}
        search={{ name: "q", label: t("ui.findInList"), value: filter.q }}
        filters={[
          {
            type: "select",
            multiple: true,
            name: "status",
            label: t("common.status"),
            value: status,
            required: usual,
            // each of the two stands alone: what it shows takes in the statuses
            options: [{ value: statusValid, label: t("adrs.status.valid"), alone: true }, { value: statusAll, label: t("adrs.status.all"), alone: true }, ...valueOptions("adrStatus", statuses).slice(1)],
          },
        ]}
      >
        <SortMenu sorts={[{ name: t("col.created"), sort: createdSort }, { name: t("adrs.col.decided"), sort: decidedSort }]} />
      </Filters>
      <Records
        name="adrs"
        paged
        label={t("adrs.title")}
        rows={page.items}
        rowKey={(adr) => adr.id}
        href={(adr) => recordHref("adr", adr.id)}
        columns={[
          { key: "id", header: t("col.id"), cell: (adr) => <Code className="text-muted">{adr.id}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: (adr) => (adr.supersededBy === null ? adr.title : <span className="text-muted">{adr.title}</span>) },
          {
            key: "status",
            header: t("common.status"),
            essential: true,
            cell: (adr) => (
              <span className="inline-flex items-center gap-2.5">
                {state(adr)}
                {successor(adr)}
              </span>
            ),
          },
          { key: "decided", header: t("adrs.col.decided"), sort: decidedSort, cell: (adr) => <Time at={adr.decidedAt} className="text-muted" /> },
          createdColumn(createdSort),
        ]}
        item={(adr) => ({
          title: adr.title,
          subtitle: adr.id,
          status: state(adr),
          // the whole row of a phone is a link, so the successor stands there as text
          facts: [
            adr.supersededBy !== null && t("adrs.supersededBy", adr.supersededBy),
            // sorted by registration, a row tells that date too
            createdSort?.ariaSort && <TimeFact key="created" name={t("col.createdShort")} at={adr.createdAt} />,
            adr.decidedAt && <TimeFact key="decided" name={t("adrs.col.decided")} at={adr.decidedAt} />,
          ],
        })}
        empty={hasFilters ? <EmptyList filtered resetHref={resetHref} /> : <Empty title={t("adrs.empty")} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={sizes} />
    </>
  );
}

export default function AdrsPage() {
  const { Page } = useKit();
  return (
    <Page title={t("nav.adrs")}>
      <NeedsProject>
        <Adrs />
      </NeedsProject>
    </Page>
  );
}
