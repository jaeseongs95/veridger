// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { anyOption, useFilters } from "@/records/filters";
import { EmptyList } from "@/records/list";
import { Button, ButtonLink } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Empty, Facts } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { Status } from "@/ui/status";
import { Code, CopyText, Time } from "@/ui/text";
import { ListPager, useDetails } from "./common";
import { RevokeAll } from "./revoke-all";
import type { Family, OAuthProps } from "./types";

const WINDOWS = ["24h", "7d", "30d"];

export function Connections() {
  const props = useProps<OAuthProps>();
  const { families, familyLive, clientNames, filter, connectionPaging, returnTo } = props;
  const { Filters, Records } = useKit();
  const names = useNames();
  const confirm = useConfirm();
  const [selected, setSelected] = useState<ReadonlySet<string | number>>(new Set());
  const [revokingAll, setRevokingAll] = useState(false);
  const chosen = families.map((family) => family.familyId).filter((id) => familyLive[id] && selected.has(id));

  const session = (family: Family) => names.session(family.authorId.value, family.createdAt);
  const app = (family: Family) => clientNames[family.clientId] ?? family.clientId;
  const state = (family: Family) =>
    familyLive[family.familyId] ? (
      <Status tone="good">{t("oauth.status.live")}</Status>
    ) : family.revocationReason ? (
      <Status tone="bad">{label("oauthReason", family.revocationReason)}</Status>
    ) : (
      <Status tone="neutral">{t("oauth.status.expired")}</Status>
    );
  // connections of one writer and one app are told apart by the end of their id; a row that is alone needs none
  const pair = (family: Family) => `${session(family)}\n${app(family)}`;
  const tail = (family: Family) =>
    families.filter((other) => pair(other) === pair(family)).length > 1 && (
      <Code className="shrink-0 text-muted">…{family.familyId.slice(-4)}</Code>
    );
  const scopes = (family: Family) => (
    <span title={family.grantedScopes}>
      {family.grantedScopes
        .split(" ")
        .filter(Boolean)
        .map((scope) => label("oauthScope", scope))
        .join(" · ")}
    </span>
  );
  const details = useDetails<Family>(session, (family) => [
    [t("oauth.families.status"), state(family)],
    [t("oauth.families.client"), app(family)],
    [t("oauth.clients.id"), <CopyText key="client" text={family.clientId} />],
    [t("oauth.families.scopes"), scopes(family)],
    [t("oauth.families.expires"), <Time key="expires" at={family.expiresAt} full />],
    [t("oauth.families.refreshed"), <Time key="refreshed" at={family.refreshedAt} full />],
    [t("oauth.families.id"), <CopyText key="id" text={family.familyId} />],
  ]);
  const revoke = (family: Family) =>
    confirm.ask({
      title: t("oauth.confirm.familyTitle"),
      body: (
        <div className="space-y-3">
          <p>{t("oauth.confirm.familyImpact")}</p>
          <Facts
            items={[
              [t("oauth.families.author"), session(family)],
              [t("oauth.families.client"), app(family)],
              [t("oauth.families.id"), <CopyText key="id" text={family.familyId} />],
            ]}
          />
        </div>
      ),
      submit: t("oauth.families.revoke"),
      action: "/oauth/grants/revoke",
      fields: { familyId: family.familyId, returnTo },
    });
  const revokeSelected = () =>
    confirm.ask({
      title: t("confirm.revokeSelected.title"),
      body: t("confirm.revokeSelected.body"),
      submit: t("confirm.revokeSelected.submit"),
      action: "/oauth/grants/revoke-selected",
      fields: { familyIds: chosen, returnTo },
      onDone: () => setSelected(new Set()),
    });
  const toggle = (key: string | number) => {
    const next = new Set(selected);
    if (!next.delete(key)) next.add(key);
    setSelected(next);
  };

  const projects = [
    anyOption(),
    ...props.oauthProjects.map((project) => ({ value: project.id, label: `${project.displayName} (${project.id})` })),
  ];
  if (filter.projectId && !props.oauthProjects.some((project) => project.id === filter.projectId))
    projects.push({ value: filter.projectId, label: filter.projectId });
  const narrowing = {
    path: "/oauth",
    keep: { tab: props.activeTab },
    // the app chosen in the list of apps narrows too, so a reset clears it with the others
    own: { clientId: filter.clientId },
    filters: [
      {
        type: "select" as const,
        name: "connections",
        label: t("oauth.families.status"),
        // the default has a value too, so that the button names it
        required: true,
        value: filter.allConnections ? "all" : "live",
        options: [
          { value: "live", label: t("oauth.filter.live") },
          { value: "all", label: t("oauth.filter.all") },
        ],
      },
      // one app chosen from the list of apps is shown by its name below, not by its id in a box
      ...(filter.clientId ? [] : [{ type: "text" as const, name: "clientId", label: t("oauth.filter.clientId"), value: filter.clientId }]),
      { type: "text" as const, name: "authorId", label: t("oauth.filter.authorId"), value: filter.authorId },
      { type: "select" as const, name: "projectId", label: t("oauth.filter.projectId"), value: filter.projectId, options: projects },
      {
        type: "select" as const,
        name: "refreshed",
        label: t("oauth.filter.refreshed"),
        value: filter.refreshed,
        options: [anyOption(), ...WINDOWS.map((window) => ({ value: window, label: t(`oauth.filter.refreshed.${window}`) }))],
      },
    ],
  };
  const { narrowed, resetHref, hrefWith } = useFilters(narrowing);
  return (
    <>
      <Filters {...narrowing} />
      <div className="flex flex-wrap items-center gap-2">
        {filter.clientId && (
          <ButtonLink
            href={hrefWith({ clientId: null })}
            aria-label={t("oauth.families.clearClient", clientNames[filter.clientId] ?? filter.clientId)}
          >
            {t("oauth.families.ofClient", clientNames[filter.clientId] ?? filter.clientId)} ×
          </ButtonLink>
        )}
        {/* the count stands below the list, with its pages; the number of all connections is on the tab */}
        <Button className="ml-auto" onClick={revokeSelected} disabled={chosen.length === 0}>
          {t("oauth.families.revokeSelected")}
          {chosen.length > 0 && ` (${chosen.length})`}
        </Button>
        {/* what ends every connection waits in the menu, away from the rows */}
        <Menu actions={[{ label: t("oauth.families.revokeAllOpen"), danger: true, onSelect: () => setRevokingAll(true) }]} />
      </div>
      <Records
        name="oauth-connections"
        paged
        label={t("oauth.families.title")}
        rows={families}
        rowKey={(family) => family.familyId}
        href={(family) => href("/grants", { q: family.authorId.value, session: family.authorId.value })}
        selection={{
          selected,
          toggle,
          can: (family) => familyLive[family.familyId] === true,
          name: (family) => t("oauth.families.selectRow", family.familyId),
        }}
        columns={[
          {
            key: "client",
            header: t("oauth.families.client"),
            main: true,
            cell: (family) => <span className="block whitespace-normal break-words">{app(family)}</span>,
          },
          {
            key: "author",
            header: t("oauth.families.author"),
            cell: (family) => (
              <span className="inline-flex items-center gap-2" title={family.authorId.value}>
                {session(family)} {tail(family)}
              </span>
            ),
          },
          // among the live ones every row would say the same
          { key: "status", header: t("oauth.families.status"), hidden: !filter.allConnections, essential: true, cell: state },
          // the day is enough in the list; the time of day is in the details
          {
            key: "expires",
            header: t("oauth.families.expires"),
            essential: true,
            cell: (family) => <Time at={family.expiresAt} className="text-muted" />,
          },
          {
            key: "refreshed",
            header: t("oauth.families.refreshed"),
            wideOnly: true,
            cell: (family) => <Time at={family.refreshedAt} full className="text-muted" />,
          },
        ]}
        item={(family) => ({
          title: <span className="line-clamp-1 break-all">{app(family)}</span>,
          status: state(family),
          facts: [
            <span key="author" className="inline-flex items-center gap-1">
              {session(family)} {tail(family)}
            </span>,
            <span key="expires">
              {t("oauth.families.expires")} <Time at={family.expiresAt} />
            </span>,
          ],
        })}
        actions={(family) => [
          { label: t("oauth.details"), onSelect: () => details.open(family) },
          // an ended connection keeps the item, dimmed, so that every row has the same menu
          { label: t("oauth.families.revokeAction"), danger: true, disabled: !familyLive[family.familyId], onSelect: () => revoke(family) },
        ]}
        empty={
          props.familyTotal === 0 ? (
            <Empty title={t("oauth.families.none")}>{t("oauth.families.noneHelp")}</Empty>
          ) : narrowed ? (
            <EmptyList filtered resetHref={resetHref} />
          ) : (
            <Empty title={t("oauth.families.noneLive")} />
          )
        }
      />
      {/* under a filter the pages are of the rows that match it, not of all connections */}
      <ListPager
        paging={connectionPaging}
        total={props.familyMatching ?? (filter.allConnections ? props.familyTotal : props.liveFamilyCount)}
        shown={families.length}
        sizes={props.sizes}
      />
      {details.dialog}
      {confirm.dialog}
      <RevokeAll open={revokingAll} onClose={() => setRevokingAll(false)} />
    </>
  );
}
