// SPDX-License-Identifier: AGPL-3.0-or-later
// Who asks for access, where the answer goes and for what.
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Facts } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { Code } from "@/ui/text";

export interface RequestProps {
  client: { clientId: string; clientName: string; registrationKind: string };
  redirectUri: string;
  redirectHost: string;
  resourceUri: string;
  requestedScopes: string[];
}

export function RequestFacts({ client, redirectUri, redirectHost, resourceUri, requestedScopes }: RequestProps) {
  return (
    <div className="space-y-4">
      {client.registrationKind === "DCR" && <Notice tone="warn">{t("oauth.consent.selfDeclared", client.clientName)}</Notice>}
      <div className="border-y py-3">
        <p className="text-sm text-muted">{t("oauth.consent.redirectHostLabel")}</p>
        <p className="text-xl font-semibold break-all">{redirectHost}</p>
        <p className="text-sm text-muted">{t("oauth.consent.redirectHostHint")}</p>
      </div>
      <Facts
        items={[
          [t("oauth.entry.client"), <strong key="name">{client.clientName}</strong>],
          [t("oauth.entry.clientId"), <Code key="id" className="break-all">{client.clientId}</Code>],
          [t("oauth.entry.redirectUri"), <Code key="redirect" className="break-all">{redirectUri}</Code>],
          [t("oauth.entry.resourceUri"), <Code key="resource" className="break-all">{resourceUri}</Code>],
          [
            t("oauth.entry.scopes"),
            <ul key="scopes" className="space-y-2">
              {requestedScopes.map((scope) => (
                <li key={scope}>
                  <Code>{scope}</Code>
                  <span className="block text-sm">{label("oauthScopeDesc", scope)}</span>
                </li>
              ))}
            </ul>,
          ],
        ]}
      />
    </div>
  );
}
