// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { createdColumn, EmptyList, type ListProps, NeedsProject, valueOptions } from "@/records/list";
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
  selectedStatus: string;
}

function Adrs() {
  const { choice, filter, page, paging, sizes, statuses, statusValid, statusAll, selectedStatus, hasFilters, resetHref } = useProps<Props>();
  const { Filters, Records, Pager } = useKit();
  // the records in force or proposed are what a list shows without a status, so they do not count as narrowing it
  const status = selectedStatus === statusValid ? null : selectedStatus === statusAll ? selectedStatus : selectedStatus.toUpperCase();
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
            name: "status",
            label: t("common.status"),
            value: status,
            options: [{ value: "", label: t("adrs.status.valid") }, { value: statusAll, label: t("adrs.status.all") }, ...valueOptions("adrStatus", statuses).slice(1)],
          },
        ]}
      />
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
            cell: (adr) => (
              <span className="inline-flex items-center gap-2.5">
                {state(adr)}
                {successor(adr)}
              </span>
            ),
          },
          { key: "decided", header: t("adrs.col.decided"), cell: (adr) => <Time at={adr.decidedAt} className="text-muted" /> },
          createdColumn(),
        ]}
        item={(adr) => ({
          title: adr.title,
          subtitle: adr.id,
          status: state(adr),
          // the whole row of a phone is a link, so the successor stands there as text
          facts: [adr.supersededBy !== null && t("adrs.supersededBy", adr.supersededBy), adr.decidedAt && <Time key="decided" at={adr.decidedAt} />],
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
