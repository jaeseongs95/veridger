// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Tabs } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Audit } from "../parts/oauth/audit";
import { Ci } from "../parts/oauth/ci";
import { Clients } from "../parts/oauth/clients";
import { Connections } from "../parts/oauth/connections";
import { Keys, useRotateKey } from "../parts/oauth/keys";
import { useMaintenance } from "../parts/oauth/maintenance";
import { CreatedClient, useRegisterClient } from "../parts/oauth/register";
import { Settings } from "../parts/oauth/settings";
import { StatusTab } from "../parts/oauth/status";
import type { OAuthProps } from "../parts/oauth/types";

export default function OAuthPage() {
  const props = useProps<OAuthProps>();
  const { Page, sheet } = useKit();
  const register = useRegisterClient();
  const maintenance = useMaintenance();
  const rotate = useRotateKey();
  // the address without a tab shows the registered apps
  const tab = props.activeTab ?? "clients";
  const tabs: [name: string, label: string, count?: number][] = [
    ["clients", t("oauth.filter.clients"), props.clientTotal],
    ["connections", t("oauth.filter.connections"), props.familyTotal],
    ["keys", t("oauth.keys.title"), props.signingKeys.length],
    ["settings", t("oauth.tab.settings")],
    ["ci", t("nav.projectCi"), props.ciTokens.length + props.ciTrustPolicies.length],
    ["audit", t("oauth.tab.audit")],
    ["status", t("oauth.tab.status")],
  ];
  return (
    <Page
      title={t("nav.oauth")}
      badges={
        <Badge tone={props.oauthEnabled ? "good" : "neutral"}>
          <span className="sr-only">{t("oauth.status.adminWeb")} </span>
          {t(props.oauthEnabled ? "oauth.status.on" : "oauth.status.off")}
        </Badge>
      }
      primary={tab === "clients" ? register.action : tab === "keys" ? rotate.action : undefined}
      actions={tab === "clients" ? maintenance.actions : undefined}
      // a phone shows all the tabs, on two lines: in one line that scrolled, the last ones were not seen
      tabs={<Tabs className={sheet ? "flex-wrap" : undefined} label={t("oauth.sections")} tabs={tabs.map(([name, text, count]) => ({ label: text, count, href: props.tabHrefs[name] ?? "/oauth", current: name === tab }))} />}
    >
      <CreatedClient />
      {tab === "clients" && <Clients register={register.open} />}
      {tab === "connections" && <Connections />}
      {tab === "keys" && <Keys />}
      {tab === "settings" && <Settings />}
      {tab === "ci" && <Ci />}
      {tab === "audit" && <Audit />}
      {tab === "status" && <StatusTab />}
      {register.dialog}
      {maintenance.dialog}
      {rotate.dialog}
    </Page>
  );
}
