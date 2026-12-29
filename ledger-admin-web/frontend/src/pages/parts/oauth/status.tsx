// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card, Disclosure, Facts, Section } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { Code, CopyText } from "@/ui/text";
import { LONG_BELOW } from "./long-value";
import type { OAuthProps } from "./types";

const onOff = (on: boolean) => <Status tone={on ? "good" : "neutral"}>{t(on ? "oauth.status.on" : "oauth.status.off")}</Status>;

export function StatusTab() {
  const props = useProps<OAuthProps>();
  const { effectiveOAuthSetting: effective, oauthSetting: stored } = props;
  return (
    <Section title={t("oauth.status.title")}>
      <Card>
        <Facts
          className={LONG_BELOW}
          items={[
            [
              t("oauth.status.adminWeb"),
              <span key="web" data-long className="flex flex-wrap items-center gap-x-3">
                {onOff(props.oauthEnabled)}
                <Code className="break-all text-muted">{`${props.enabledSetting}=${props.oauthEnabled}`}</Code>
              </span>,
            ],
            [
              t("oauth.status.effectiveState"),
              <span key="state" className="flex flex-wrap items-center gap-x-3">
                <Status tone={effective.opState === "ON" ? "good" : effective.opState === "PAUSED" ? "warn" : "neutral"}>{t(`oauth.opState.${effective.opState}`)}</Status>
                <span className="text-muted">{t("oauth.status.storedState", t(`oauth.opState.${stored.opState}`))}</span>
              </span>,
            ],
            [
              t("oauth.status.dcrUsage"),
              <span key="dcr" className="flex flex-wrap items-center gap-x-3">
                {onOff(effective.dcrEnabled)}
                <span className="text-muted">{t("oauth.status.dcrCount", props.liveDynamicClients, effective.dcrMaxClients)}</span>
              </span>,
            ],
            [t("oauth.status.pendingConsents"), props.livePendingConsents],
            [
              t("oauth.resource.label"),
              <span key="resource" data-long className="grid gap-1">
                <CopyText text={props.mcpResourceUrl} />
                <Code className="break-all text-xs text-muted">{props.resourceSetting}</Code>
              </span>,
            ],
            [t("oauth.status.mcpServer"), t("oauth.status.mcpUnknown")],
          ]}
        />
      </Card>
      <Disclosure title={t("oauth.status.mcpHowTo")}>
        <div className="space-y-2">
          <p>{t("oauth.status.mcpHowToText")}</p>
          <CopyText text={props.mcpCheckCommand} />
          <p>{t("oauth.status.mcpHowToResult")}</p>
        </div>
      </Disclosure>
      {!props.oauthEnabled && (
        <>
          <Notice tone="info">{t("oauth.enable.preRegister")}</Notice>
          <Disclosure title={t("oauth.enable.title")}>
            <div className="space-y-2">
              <ol className="list-decimal space-y-1 pl-5">
                <li>{t("oauth.enable.step1")}</li>
                <li>{t("oauth.enable.step2")}</li>
                <li>{t("oauth.enable.step3")}</li>
              </ol>
              <p className="text-sm text-muted">{t("oauth.enable.docs")}</p>
            </div>
          </Disclosure>
        </>
      )}
    </Section>
  );
}
