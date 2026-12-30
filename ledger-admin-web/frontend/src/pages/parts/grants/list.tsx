// SPDX-License-Identifier: AGPL-3.0-or-later
// The sessions: what narrows the list, what it sums up to and its rows.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { anyOption } from "@/records/filters";
import { ButtonLink } from "@/ui/button";
import { Empty } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code, Time } from "@/ui/text";
import { type GrantsProps, hostName, sessionLabel } from "./model";
import { ScopeFilter } from "./scope-filter";

const token = (value: string, unset: string) => (value === unset ? "" : value.toLowerCase());

/** `compact`: the list shares its row with the detail, so the filters that are not in use wait behind one button. */
function Narrowing({ compact }: { compact: boolean }) {
  const props = useProps<GrantsProps>();
  const { filter } = props;
  const { Filters } = useKit();
  const scope = (filter.scope ?? []).flatMap((value) => value.split(",")).filter(Boolean);
  const projects = [anyOption(), ...props.filterProjects.map((one) => ({ value: one.id, label: one.active ? one.displayName : `${one.displayName} (${t("projects.inactive")})` }))];
  // an older link may name a project by its name; it stays visible, because it narrows the list
  if (filter.project && !projects.some((one) => one.value === filter.project)) projects.push({ value: filter.project, label: filter.project });
  return (
      <Filters
        path="/grants"
        own={{ scope: scope.join(",") }}
        search={{ name: "q", label: t("grants.filter.session"), value: filter.q }}
        filters={[
          { type: "select", more: compact, name: "host", multiple: true, label: t("grants.filter.host"), value: filter.host, options: [anyOption(), ...props.filterHosts.map((host) => ({ value: host, label: hostName(host) }))] },
          { type: "select", more: compact, name: "project", label: t("common.project"), value: filter.project, options: projects },
          {
            type: "select",
            more: compact,
            name: "status",
            label: t("grants.filter.status"),
            value: token(filter.statusValue, "ANY"),
            options: props.statuses.map((status) => ({ value: token(status, "ANY"), label: label("grantStatus", status) })),
          },
          {
            type: "select",
            more: compact,
            name: "sort",
            label: t("grants.sort.label"),
            required: true,
            // every order has a value, so that the button names the present one
            value: filter.sortValue.toLowerCase(),
            options: props.sorts.map((sort) => ({ value: sort.toLowerCase(), label: label("grantSort", sort) })),
          },
        ]}
      >
        <ScopeFilter chosen={scope} />
      </Filters>
  );
}

export function SessionList({ compact = false }: { compact?: boolean }) {
  const props = useProps<GrantsProps>();
  const { Records, Pager } = useKit();
  const expiry = (at: string | null) => (at ? <Time at={at} /> : <span className="text-muted">{t("grants.never")}</span>);
  return (
    <div className="min-w-0 space-y-3">
      <Narrowing compact={compact} />
      <Records
        name="grant-sessions"
        paged
        label={t("grants.sessions.caption")}
        rows={props.rows}
        rowKey={(row) => row.author}
        href={(row) => row.href}
        columns={[
          {
            key: "session",
            header: t("grants.col.session"),
            main: true,
            cell: (row) => (
              <span aria-current={row.selected ? "true" : undefined} title={row.author} className="flex min-w-0 items-center gap-2 aria-[current]:font-semibold aria-[current]:text-accent">
                {/* a badge that gives way to a long name stands one letter to a line */}
                {row.selected && <Badge tone="info" className="shrink-0 whitespace-nowrap">{t("grants.row.selected")}</Badge>}
                <span className="min-w-0 truncate">{sessionLabel(row.label, row.author)}</span>
                {/* sessions of one name are told apart by the end of their id */}
                {row.label !== row.author && <Code className="shrink-0 text-muted">…{row.author.slice(-4)}</Code>}
              </span>
            ),
          },
          { key: "projects", header: t("grants.col.projects"), align: "end", cell: (row) => row.card.projectCount },
          { key: "expiry", header: t("grants.col.expiry"), essential: true, cell: (row) => expiry(row.earliestExpiry) },
        ]}
        item={(row) => ({
          title: <span className="line-clamp-1 break-all">{sessionLabel(row.label, row.author)}</span>,
          status: `${t("grants.col.projects")} ${row.card.projectCount}`,
          facts: [
            row.alias && row.card.host ? hostName(row.card.host) : null,
            row.label !== row.author && <Code key="id">…{row.author.slice(-4)}</Code>,
            <span key="expiry">
              {t("grants.col.expiry")} {row.earliestExpiry ? <Time at={row.earliestExpiry} /> : t("grants.never")}
            </span>,
          ],
        })}
        empty={
          props.sessionTotal === 0 ? (
            <Empty title={t("grants.sessions.emptyTitle")}>
              {t("grants.sessions.emptyHelp")}
            </Empty>
          ) : (
            <Empty title={t("grants.sessions.noMatch")} action={<ButtonLink href={props.resetHref}>{t("common.resetFilters")}</ButtonLink>} />
          )
        }
      />
      <Pager paging={props.paging} total={props.matchingCount} shown={props.rows.length} sizes={props.sizes} />
    </div>
  );
}
