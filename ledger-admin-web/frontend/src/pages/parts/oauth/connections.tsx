// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { anyOption } from "@/records/filters";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Empty, Facts } from "@/ui/layout";
import { Status } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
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

  const projects = [anyOption(), ...props.oauthProjects.map((project) => ({ value: project.id, label: `${project.displayName} (${project.id})` }))];
  if (filter.projectId && !props.oauthProjects.some((project) => project.id === filter.projectId)) projects.push({ value: filter.projectId, label: filter.projectId });
  return (
    <>
      <Filters
        path="/oauth"
        keep={{ tab: props.activeTab }}
        filters={[
          {
            type: "select",
            name: "connections",
            label: t("oauth.families.status"),
            value: filter.allConnections ? "all" : "",
            options: [
              { value: "", label: t("oauth.filter.live") },
              { value: "all", label: t("oauth.filter.all") },
            ],
          },
          { type: "text", name: "clientId", label: t("oauth.filter.clientId"), value: filter.clientId },
          { type: "text", name: "authorId", label: t("oauth.filter.authorId"), value: filter.authorId },
          { type: "select", name: "projectId", label: t("oauth.filter.projectId"), value: filter.projectId, options: projects },
          {
            type: "select",
            name: "refreshed",
            label: t("oauth.filter.refreshed"),
            value: filter.refreshed,
            options: [anyOption(), ...WINDOWS.map((window) => ({ value: window, label: t(`oauth.filter.refreshed.${window}`) }))],
          },
        ]}
      />
      <div className="flex flex-wrap items-center gap-2">
        <p className="mr-auto text-sm text-muted">{t("oauth.families.count", props.liveFamilyCount, props.familyTotal)}</p>
        <Button onClick={revokeSelected} disabled={chosen.length === 0}>
          {t("oauth.families.revokeSelected")}
          {chosen.length > 0 && ` (${chosen.length})`}
        </Button>
        <Button look="danger" onClick={() => setRevokingAll(true)}>
          {t("oauth.families.revokeAllOpen")}
        </Button>
      </div>
      <Records
        name="oauth-connections"
        paged
        label={t("oauth.families.title")}
        rows={families}
        rowKey={(family) => family.familyId}
        href={(family) => href("/grants", { q: family.authorId.value, session: family.authorId.value })}
        selection={{ selected, toggle, can: (family) => familyLive[family.familyId] === true, name: (family) => t("oauth.families.selectRow", family.familyId) }}
        columns={[
          { key: "author", header: t("oauth.families.author"), main: true, cell: (family) => <span title={family.authorId.value}>{session(family)}</span> },
          { key: "status", header: t("oauth.families.status"), cell: state },
          { key: "client", header: t("oauth.families.client"), cell: (family) => <span className="block max-w-48 truncate">{app(family)}</span> },
          { key: "scopes", header: t("oauth.families.scopes"), desktopOnly: true, cell: scopes },
          { key: "expires", header: t("oauth.families.expires"), wideOnly: true, cell: (family) => <Time at={family.expiresAt} className="text-muted" /> },
          { key: "refreshed", header: t("oauth.families.refreshed"), largeOnly: true, desktopOnly: true, cell: (family) => <Time at={family.refreshedAt} className="text-muted" /> },
        ]}
        item={(family) => ({
          title: session(family),
          subtitle: family.familyId,
          status: state(family),
          facts: [app(family), <Time key="expires" at={family.expiresAt} />],
        })}
        actions={(family) => [
          { label: t("oauth.details"), onSelect: () => details.open(family) },
          familyLive[family.familyId] && { label: t("oauth.families.revokeAction"), danger: true, onSelect: () => revoke(family) },
        ]}
        empty={
          props.familyTotal === 0 ? (
            <Empty title={t("oauth.families.none")}>{t("oauth.families.noneHelp")}</Empty>
          ) : (
            <Empty title={t("oauth.families.noneLive")} />
          )
        }
      />
      <ListPager paging={connectionPaging} shown={families.length} sizes={props.sizes} />
      {details.dialog}
      {confirm.dialog}
      <RevokeAll open={revokingAll} onClose={() => setRevokingAll(false)} />
    </>
  );
}
