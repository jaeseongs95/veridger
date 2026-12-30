// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card, Disclosure, Facts, Section } from "@/ui/layout";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, CopyText } from "@/ui/text";
import { LONG_BELOW } from "./long-value";
import type { OAuthProps } from "./types";

const onOff = (on: boolean) => <Status tone={on ? "good" : "neutral"}>{t(on ? "oauth.status.on" : "oauth.status.off")}</Status>;

export function StatusTab() {
  const props = useProps<OAuthProps>();
  const { effectiveOAuthSetting: effective, oauthSetting: stored } = props;
  // the state is told here only: whether it was chosen on the screen, and what was chosen when something else is in force
  const chosenHere = stored.updatedAt !== null && stored.opState === effective.opState;
  return (
    <Section title={t("oauth.status.title")} quiet>
      <Card>
        <Facts
          className={LONG_BELOW}
          items={[
            [
              t("oauth.status.adminWeb"),
              <div key="web" data-long className="space-y-1">
                {onOff(props.oauthEnabled)}
                <Disclosure plain title={t("oauth.status.settingKey")}>
                  <Code className="break-all text-muted">{`${props.enabledSetting}=${props.oauthEnabled}`}</Code>
                </Disclosure>
              </div>,
            ],
            [
              t("oauth.status.effectiveState"),
              <span key="state" className="flex flex-wrap items-center gap-x-3">
                <Status tone={effective.opState === "ON" ? "good" : effective.opState === "PAUSED" ? "warn" : "neutral"}>{t(`oauth.opState.${effective.opState}`)}</Status>
                <Badge tone={chosenHere ? "info" : "neutral"}>{t(chosenHere ? "oauth.settings.changedHere" : "oauth.settings.fromServer")}</Badge>
                {stored.opState !== effective.opState && <span className="text-muted">{t("oauth.status.storedState", t(`oauth.opState.${stored.opState}`))}</span>}
              </span>,
            ],
            [
              t("oauth.status.dcrUsage"),
              <span key="dcr" className="flex flex-wrap items-center gap-x-3">
                <span className="text-muted">{t("oauth.status.dcrCount", props.liveDynamicClients, effective.dcrMaxClients)}</span>
              </span>,
            ],
            [t("oauth.status.pendingConsents"), t("common.rowCount", props.livePendingConsents)],
            [
              t("oauth.resource.label"),
              <span key="resource" data-long>
                <CopyText text={props.mcpResourceUrl} />
              </span>,
            ],
            // how to find out stands beside the answer that says it is not known here
            [
              t("oauth.status.mcpServer"),
              <div key="mcp" data-long className="space-y-1">
                <p>{t("oauth.status.mcpUnknown")}</p>
                <Disclosure plain title={t("oauth.status.mcpHowTo")}>
                  <div className="space-y-2">
                    <p>{t("oauth.status.mcpHowToText")}</p>
                    <CopyText text={props.mcpCheckCommand} />
                    <p>{t("oauth.status.mcpHowToResult")}</p>
                  </div>
                </Disclosure>
              </div>,
            ],
          ]}
        />
      </Card>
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
