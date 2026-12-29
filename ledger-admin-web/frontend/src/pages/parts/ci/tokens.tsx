// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useConfirm } from "@/ui/confirm";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, None, Time } from "@/ui/text";
import { type CiProps, type CiToken, ciPath } from "./types";

export function TokenForm({ onSaved }: { onSaved: () => void }) {
  const { projectId, tokenForm, activeMilestones, limits } = useProps<CiProps>();
  const form = usePageForm(`${ciPath(projectId)}/tokens`, { label: tokenForm.label, milestoneId: tokenForm.milestoneId, ttlDays: tokenForm.ttlDays }, { onSaved });
  return (
    <Form form={form} save={t("ci.tokens.issue")}>
      <Field label={t("ci.tokens.label")} error={form.error("tokenLabel")}>
        {(control) => <Input {...control} {...form.bind("label")} required maxLength={limits.ciTokenLabel} />}
      </Field>
      <Field label={t("ci.tokens.milestone")} error={form.error("tokenMilestone")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("milestoneId")}
            options={[{ value: "", label: t("ci.tokens.allMilestones") }, ...activeMilestones.map((milestone) => ({ value: milestone.id, label: milestone.name }))]}
          />
        )}
      </Field>
      <Field label={t("ci.tokens.ttlDays")} error={form.error("ttlDays")}>
        {(control) => <Input {...control} {...form.bind("ttlDays")} type="number" inputMode="numeric" min={1} max={90} required />}
      </Field>
    </Form>
  );
}

export function Tokens() {
  const { projectId, ciTokens, milestoneNames, now } = useProps<CiProps>();
  const { Records } = useKit();
  const { ask, dialog } = useConfirm();
  const { shown, more } = useFew(ciTokens, 10, 50);
  const live = (token: CiToken) => !token.isRevoked && Date.parse(token.expiresAt) > Date.parse(now);
  const status = (token: CiToken) => (
    <Status tone={live(token) ? "good" : "neutral"}>{t(token.isRevoked ? "oauth.status.revoked" : live(token) ? "oauth.status.live" : "oauth.status.expired")}</Status>
  );
  const milestone = (token: CiToken) =>
    token.milestoneId ? (milestoneNames[token.milestoneId] ?? token.milestoneId) : <span className="text-muted">{t("ci.tokens.allMilestones")}</span>;
  const revoke = (token: CiToken) => ({
    label: t("ci.tokens.revokeAction"),
    danger: true,
    onSelect: () =>
      ask({
        title: t("confirm.ciToken.title"),
        body: t("confirm.ciToken.body", token.label),
        submit: t("confirm.ciToken.submit"),
        action: `${ciPath(projectId)}/tokens/revoke`,
        fields: { tokenId: token.id },
      }),
  });
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted">{t("ci.tokens.intro")}</p>
      <Records
        name="ci-tokens"
        paged
        label={t("ci.tokens.title")}
        rows={shown}
        rowKey={(token) => token.id}
        columns={[
          { key: "label", header: t("ci.tokens.label"), main: true, cell: (token) => token.label },
          { key: "status", header: t("oauth.clients.status"), cell: status },
          { key: "milestone", header: t("ci.tokens.col.milestone"), cell: milestone },
          { key: "expires", header: t("ci.tokens.expires"), cell: (token) => <Time at={token.expiresAt} /> },
          { key: "used", header: t("ci.tokens.lastUsed"), desktopOnly: true, cell: (token) => (token.lastUsedAt ? <Time at={token.lastUsedAt} /> : <None />) },
          { key: "prefix", header: t("ci.tokens.prefix"), desktopOnly: true, cell: (token) => <Code>{`${token.tokenPrefix}…`}</Code> },
        ]}
        item={(token) => ({
          title: token.label,
          subtitle: `${token.tokenPrefix}…`,
          status: status(token),
          facts: [
            milestone(token),
            <span key="expires">
              {t("ci.tokens.expires")} <Time at={token.expiresAt} />
            </span>,
            token.lastUsedAt && (
              <span key="used">
                {t("ci.tokens.lastUsed")} <Time at={token.lastUsedAt} />
              </span>
            ),
          ],
        })}
        actions={(token) => [live(token) && revoke(token)]}
        empty={<Empty title={t("ci.tokens.none")} />}
      />
      {more}
      {dialog}
    </div>
  );
}
