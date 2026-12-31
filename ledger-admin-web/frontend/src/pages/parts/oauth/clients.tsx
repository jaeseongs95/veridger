// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { Empty } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
import { ClientDialogs, type ClientChange } from "./client-dialogs";
import { ListPager, useDetails } from "./common";
import type { Client, OAuthProps } from "./types";

const state = (client: Client) => (
  <Status tone={client.isLive ? "good" : "bad"}>{t(client.isLive ? "oauth.status.live" : "oauth.status.revoked")}</Status>
);

export function Clients({ register }: { register: () => void }) {
  const props = useProps<OAuthProps>();
  const { clients, clientPaging, filter, liveFamiliesByClient: connections } = props;
  const { Filters, Records } = useKit();
  const [change, setChange] = useState<ClientChange | null>(null);
  const kind = (client: Client) => label("oauthRegKind", client.registrationKind);
  const method = (client: Client) => label("oauthAuthMethod", client.authMethod);
  const details = useDetails<Client>(
    (client) => client.clientName,
    (client) => [
      [t("oauth.clients.status"), state(client)],
      [t("oauth.clients.id"), <CopyText key="id" text={client.clientId} />],
      [t("oauth.clients.kind"), `${kind(client)} · ${method(client)}`],
      [
        t("oauth.clients.redirects"),
        <ul key="uris" className="space-y-1">
          {client.redirectUris.map((uri) => (
            <li key={uri}>
              <CopyText text={uri} />
            </li>
          ))}
        </ul>,
      ],
      [t("oauth.clients.created"), <Time key="at" at={client.createdAt} full />],
    ],
  );
  const connectionsHref = (client: Client) => href("/oauth", { tab: "connections", clientId: client.clientId });
  return (
    <>
      {!props.oauthEnabled && (
        <Notice
          tone="info"
          actions={<ButtonLink href={props.tabHrefs.status ?? "/oauth?tab=status"}>{t("oauth.enable.title")}</ButtonLink>}
        >
          {t("oauth.enable.preRegister")}
        </Notice>
      )}
      <Filters
        path="/oauth"
        keep={{ tab: props.activeTab }}
        filters={[
          {
            type: "select",
            name: "clients",
            label: t("oauth.clients.status"),
            required: true,
            value: filter.allClients ? "all" : "live",
            options: [
              { value: "live", label: t("oauth.filter.live") },
              { value: "all", label: t("oauth.filter.all") },
            ],
          },
        ]}
      />
      <Records
        name="oauth-clients"
        paged
        label={t("oauth.clients.title")}
        rows={clients}
        rowKey={(client) => client.clientId}
        columns={[
          { key: "name", header: t("oauth.clients.name"), main: true, cell: (client) => client.clientName },
          // among the live ones every row would say the same
          { key: "status", header: t("oauth.clients.status"), hidden: !filter.allClients, essential: true, cell: state },
          {
            key: "kind",
            header: t("oauth.clients.kind"),
            largeOnly: true,
            desktopOnly: true,
            cell: (client) => `${kind(client)} · ${method(client)}`,
          },
          { key: "connections", header: t("oauth.filter.connections"), align: "end", cell: (client) => connections[client.clientId] ?? 0 },
          {
            key: "id",
            header: t("oauth.clients.id"),
            desktopOnly: true,
            cell: (client) => <CopyText text={client.clientId} className="w-max max-w-72 whitespace-normal" />,
          },
          {
            key: "created",
            header: t("oauth.clients.created"),
            essential: true,
            cell: (client) => <Time at={client.createdAt} className="text-muted" />,
          },
        ]}
        item={(client) => ({
          title: <span className="line-clamp-2 break-all">{client.clientName}</span>,
          status: state(client),
          facts: [
            kind(client),
            <span key="at">
              {t("oauth.clients.created")} <Time at={client.createdAt} />
            </span>,
          ],
        })}
        actions={(client) => [
          { label: t("oauth.details"), onSelect: () => details.open(client) },
          { label: t("oauth.clients.connections"), href: connectionsHref(client) },
          client.isLive &&
            client.registrationKind === "MANUAL" && {
              label: t("oauth.clients.editAction"),
              onSelect: () => setChange({ type: "edit", client, shown: props.clientShown[client.clientId] ?? "" }),
            },
          client.isLive && { label: t("oauth.clients.revokeAction"), danger: true, onSelect: () => setChange({ type: "revoke", client }) },
        ]}
        empty={
          props.clientTotal === 0 ? (
            <Empty
              title={t("oauth.clients.none")}
              action={
                <Button icon={<Plus />} onClick={register}>
                  {t("oauth.register.title")}
                </Button>
              }
            />
          ) : (
            <Empty title={t("oauth.clients.noneLive")} />
          )
        }
      />
      <ListPager
        paging={clientPaging}
        total={filter.allClients ? props.clientTotal : props.liveClientCount}
        shown={clients.length}
        sizes={props.sizes}
      />
      {details.dialog}
      <ClientDialogs change={change} onClose={() => setChange(null)} />
    </>
  );
}
