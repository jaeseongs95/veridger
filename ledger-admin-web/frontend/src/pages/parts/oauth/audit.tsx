// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { ChevronRight, ChevronsLeft } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { stepAsAsked } from "@/lib/asked";
import { shortTime } from "@/lib/format";
import { hasText, t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { anyOption, useFilters } from "@/records/filters";
import { EmptyList, valueOptions } from "@/records/list";
import { ButtonLink } from "@/ui/button";
import { Empty, Section } from "@/ui/layout";
import { None, Time } from "@/ui/text";
import { useDetails } from "./common";
import type { AuditEntry, OAuthProps } from "./types";

/** The length that the server cuts a detail to (OwnerAuditWriter). */
const DETAIL_MAX = 1000;

/** What a value of the detail is called; a name without a word of its own is at least read as words. */
function wordOf(name: string): string {
  const key = `auditDetail.${name}`;
  return hasText(key) ? t(key) : name.replaceAll("_", " ");
}

/** The pairs of a detail as lines; a line said several times is said once, with how often, and a cut detail says that it is cut. */
function told(entry: AuditEntry): string[] {
  const times = new Map<string, number>();
  for (const { name, value } of entry.details) {
    const line = name ? `${wordOf(name)}: ${value}` : value;
    times.set(line, (times.get(line) ?? 0) + 1);
  }
  const lines = [...times].map(([line, count]) => (count > 1 ? t("oauth.audit.repeated", line, count) : line));
  if ([...(entry.detail ?? "")].length >= DETAIL_MAX) lines.push(t("oauth.audit.cut"));
  return lines;
}

export function Audit() {
  const {
    auditEntries,
    auditNextHref,
    auditActorMethods,
    auditClientNames = {},
    projectNames,
    filter,
    auditActions = [],
    auditDayChoices = [],
  } = useProps<OAuthProps>();
  const { Records, Filters } = useKit();
  const names = useNames();
  const { url } = usePage();
  const later = new URLSearchParams(url.split("?", 2)[1]).has("auditAfter");
  const actor = (entry: AuditEntry) => <span title={entry.actor}>{names.session(entry.actor, entry.at)}</span>;
  const operation = (entry: AuditEntry) => label("ownerAction", entry.operation);
  // a client is told by its name where the record holds it
  const subject = (entry: AuditEntry) => {
    const id = entry.subject.trim();
    // the name the record holds is the one of its time, else the one the client has now
    const client = entry.details.find((pair) => pair.name === "client_name")?.value ?? auditClientNames[id];
    return (
      projectNames[id] ??
      (id.startsWith("oc_") ? (client ?? t("oauth.audit.clientEnding", id.slice(-6))) : label("auditSubject", entry.subject))
    );
  };
  const method = (entry: AuditEntry) => label("signInMethod", auditActorMethods[entry.id]);
  const details = useDetails<AuditEntry>(operation, (entry) => [
    [t("oauth.audit.subject"), <span key="subject" title={entry.subject}>{subject(entry)}</span>],
    [t("oauth.audit.method"), method(entry)],
    [t("oauth.audit.actor"), actor(entry)],
    [t("oauth.audit.at"), <Time key="at" at={entry.at} full />],
    [
      t("oauth.audit.detail"),
      entry.details.length ? (
        <span key="detail" className="break-words whitespace-pre-line">
          {told(entry).join("\n")}
        </span>
      ) : (
        <None key="detail" />
      ),
    ],
  ]);
  const narrowing = {
    path: "/oauth",
    keep: { tab: "audit" },
    search: { name: "auditText", label: t("oauth.audit.search"), value: filter.auditText ?? null },
    filters: [
      {
        type: "select" as const,
        name: "auditAction",
        multiple: true,
        label: t("oauth.audit.operation"),
        value: filter.auditAction ?? null,
        options: valueOptions("ownerAction", auditActions),
      },
      {
        type: "select" as const,
        name: "auditDays",
        label: t("oauth.audit.period"),
        value: filter.auditDays ?? null,
        options: [anyOption(), ...auditDayChoices.map((days) => ({ value: String(days), label: t("oauth.audit.days", days) }))],
      },
    ],
  };
  // this also draws the links below again when what is asked for changes
  const { narrowed, resetHref, hrefWith } = useFilters(narrowing);
  return (
    <Section title={t("oauth.audit.title")} description={t("oauth.audit.intro")}>
      {/* the records grow without end: they are narrowed to one action or to the last days, never counted whole */}
      <Filters {...narrowing} />
      <Records
        name="oauth-audit"
        paged
        label={t("oauth.audit.title")}
        rows={auditEntries}
        rowKey={(entry) => entry.id}
        columns={[
          { key: "operation", header: t("oauth.audit.operation"), main: true, cell: operation },
          {
            key: "subject",
            header: t("oauth.audit.subject"),
            essential: true,
            cell: (entry) => (
              <span className="block w-max max-w-56 whitespace-normal break-words @max-[58rem]:max-w-40">{subject(entry)}</span>
            ),
          },
          { key: "method", header: t("oauth.audit.method"), wideOnly: true, cell: method },
          { key: "actor", header: t("oauth.audit.actor"), desktopOnly: true, cell: actor },
          // a record that does not say when it was made says little: the other columns give way first
          { key: "at", header: t("oauth.audit.at"), essential: true, cell: (entry) => <Time at={entry.at} full /> },
          {
            key: "detail",
            header: t("oauth.audit.detail"),
            desktopOnly: true,
            cell: (entry) =>
              entry.details.length ? (
                <span className="block w-max max-w-64 whitespace-normal break-words @max-[58rem]:max-w-40">{told(entry).join(" · ")}</span>
              ) : (
                <None />
              ),
          },
        ]}
        item={(entry) => ({
          title: <span>{operation(entry)}</span>,
          status: <span className="block">{subject(entry)}</span>,
          // the records of one day are told apart by their time
          facts: [<Time key="at" at={entry.at} full />],
        })}
        actions={(entry) => [{ label: t("oauth.details"), onSelect: () => details.open(entry) }]}
        empty={narrowed ? <EmptyList filtered resetHref={resetHref} /> : <Empty title={t("oauth.audit.none")} />}
      />
      {/* the whole audit trail is not counted: it grows without end, and counting it would read all of it on every page */}
      {(auditNextHref || later) && (
        <nav aria-label={t("paging.label")} className="flex flex-wrap items-center justify-end gap-2 text-sm text-muted">
          {/* without a count, the times of the first and the last record say where in the trail the page is */}
          {auditEntries.length > 0 && (
            <p className="mr-auto tabular-nums">
              {t("oauth.audit.shown", auditEntries.length, shortTime(auditEntries.at(-1)!.at), shortTime(auditEntries[0]!.at))}
            </p>
          )}
          {later && (
            <ButtonLink href={hrefWith({})} icon={<ChevronsLeft />}>
              {t("oauth.audit.newest")}
            </ButtonLink>
          )}
          {auditNextHref && (
            <ButtonLink href={stepAsAsked(auditNextHref, url)} icon={<ChevronRight />}>
              {t("paging.next")}
            </ButtonLink>
          )}
        </nav>
      )}
      {details.dialog}
    </Section>
  );
}
