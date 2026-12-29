// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card, Facts } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import { Badge } from "@/ui/status";
import { Code, None } from "@/ui/text";
import { shortDuration } from "./duration";
import { LONG_BELOW } from "./long-value";
import { RuntimeForm } from "./runtime-form";
import { TokenPolicy } from "./token-policy";
import type { OAuthProps } from "./types";

/** A value in force; only what was chosen on this page is marked. */
const From = ({ screen, children }: { screen: boolean; children: ReactNode }) => (
  <span className="flex flex-wrap items-center gap-x-3 gap-y-1">
    <span>{children}</span>
    {screen && <Badge tone="neutral">{t("oauth.settings.changedHere")}</Badge>}
  </span>
);

const onOff = (on: boolean) => t(on ? "oauth.status.on" : "oauth.status.off");

/** What is in force now, above the forms that change it. */
function Current() {
  const { oauthSetting: stored, effectiveOAuthSetting: effective, tokenPolicy, mcpResourceUrl, resourceSetting } = useProps<OAuthProps>();
  const lifetime = (value: string | null) => <From screen={tokenPolicy.overridden}>{value ? shortDuration(value) : <None />}</From>;
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted">{t("oauth.settings.fromFile")}</p>
      <Card>
        <Facts
          className={LONG_BELOW}
          items={[
            [t("oauth.settings.opState"), <From key="op" screen={stored.updatedAt !== null && stored.opState === effective.opState}>{t(`oauth.opState.${effective.opState}`)}</From>],
            [
              t("oauth.resource.label"),
              <span key="resource" data-long className="grid gap-1">
                <Code className="break-all">{mcpResourceUrl}</Code>
                <Code className="break-all text-xs text-muted">{resourceSetting}</Code>
              </span>,
            ],
            [t("oauth.settings.dcrEnabled"), <From key="dcr" screen={stored.dcrEnabledFlag !== null}>{onOff(effective.dcrEnabled)}</From>],
            [t("oauth.settings.dcrMaxClients"), <From key="max" screen={stored.dcrMaxClients !== null}>{effective.dcrMaxClients}</From>],
            [t("oauth.settings.dcrRedirectHosts"), effective.dcrRedirectHosts.length ? <span data-long className="break-all">{effective.dcrRedirectHosts.join(", ")}</span> : <None key="hosts" />],
            [t("oauth.settings.pruneRetention"), <From key="prune" screen={stored.pruneRetentionSec !== null}>{shortDuration(effective.pruneRetention)}</From>],
            [t("oauth.tokenPolicy.accessLabel"), lifetime(tokenPolicy.accessTokenTtl)],
            [t("oauth.tokenPolicy.refreshLabel"), lifetime(tokenPolicy.refreshTokenTtl)],
          ]}
        />
      </Card>
    </div>
  );
}

export function Settings() {
  return (
    <Parts inside
      parts={[
        { key: "current", title: t("oauth.settings.current"), content: <Current /> },
        { key: "runtime", title: t("oauth.settings.title"), content: <RuntimeForm />, keep: true },
        { key: "lifetimes", title: t("oauth.tokenPolicy.title"), content: <TokenPolicy />, keep: true },
      ]}
    />
  );
}
