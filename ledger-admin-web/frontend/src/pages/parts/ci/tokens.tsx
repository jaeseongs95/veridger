// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty, Facts } from "@/ui/layout";
import { useNarrowed } from "./narrow";
import { useFew } from "@/ui/more";
import { Code, None, Time } from "@/ui/text";
import { isLive, TokenState } from "./token-state";
import { type CiProps, type CiToken, ciPath } from "./types";

/** The choice of every milestone in the form; the server takes it as no milestone. */
const ALL_MILESTONES = "*";

export function TokenForm({ onSaved }: { onSaved: () => void }) {
  const { projectId, tokenForm, activeMilestones, limits } = useProps<CiProps>();
  const form = usePageForm(`${ciPath(projectId)}/tokens`, { label: tokenForm.label, milestoneId: tokenForm.milestoneId, ttlDays: tokenForm.ttlDays }, {
    onSaved,
    send: (data) => ({ ...data, milestoneId: data.milestoneId === ALL_MILESTONES ? "" : data.milestoneId }),
  });
  return (
    // the widest token is not the one that stands chosen at the start: the range is picked by name
    <Form form={form} save={t("ci.tokens.issue")} blocked={form.data.milestoneId === ""}>
      <Field label={t("ci.tokens.label")} error={form.error("tokenLabel")}>
        {(control) => <Input {...control} {...form.bind("label")} required maxLength={limits.ciTokenLabel} />}
      </Field>
      <Field label={t("ci.tokens.milestone")} hint={t("ci.tokens.milestoneHint")} error={form.error("tokenMilestone")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("milestoneId")}
            options={[
              { value: "", label: t("ci.tokens.chooseMilestone") },
              ...activeMilestones.map((milestone) => ({ value: milestone.id, label: milestone.name })),
              { value: ALL_MILESTONES, label: t("ci.tokens.allMilestones") },
            ]}
          />
        )}
      </Field>
      <Field label={t("ci.tokens.ttlDays")} error={form.error("ttlDays")}>
        {(control) => <Input {...control} {...form.bind("ttlDays")} type="number" inputMode="numeric" min={1} max={90} required />}
      </Field>
    </Form>
  );
}

export function Tokens({ add }: { add: () => void }) {
  const { projectId, ciTokens, milestoneNames, now } = useProps<CiProps>();
  const { Records } = useKit();
  const { ask, dialog } = useConfirm();
  const [details, setDetails] = useState<CiToken | null>(null);
  const stateOf = (token: CiToken) => (token.isRevoked ? "revoked" : isLive(token, now) ? "live" : "expired");
  const { rows, bar } = useNarrowed(ciTokens, {
    text: (token) => `${token.label} ${token.tokenPrefix}`,
    choice: { label: t("oauth.clients.status"), of: stateOf, options: ["live", "revoked", "expired"].map((one) => ({ value: one, label: t(`oauth.status.${one}`) })) },
  });
  const { shown, more } = useFew(rows);
  const status = (token: CiToken) => <TokenState token={token} now={now} />;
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
      <div className="flex justify-end">
        <Button look="primary" icon={<Plus />} onClick={add}>
          {t("ci.tokens.issue")}
        </Button>
      </div>
      <p className="text-sm text-muted">{t("ci.tokens.intro")}</p>
      {bar}
      <Records
        name="ci-tokens"
        paged
        label={t("ci.tokens.title")}
        rows={shown}
        rowKey={(token) => token.id}
        columns={[
          { key: "label", header: t("ci.tokens.label"), main: true, cell: (token) => token.label },
          { key: "status", header: t("oauth.clients.status"), essential: true, cell: status },
          { key: "milestone", header: t("ci.tokens.col.milestone"), cell: milestone },
          { key: "expires", header: t("ci.tokens.expires"), essential: true, cell: (token) => <Time at={token.expiresAt} /> },
          { key: "used", header: t("ci.tokens.lastUsed"), desktopOnly: true, cell: (token) => (token.lastUsedAt ? <Time at={token.lastUsedAt} /> : <None />) },
          { key: "prefix", header: t("ci.tokens.prefix"), desktopOnly: true, cell: (token) => <Code>{`${token.tokenPrefix}…`}</Code> },
        ]}
        item={(token) => ({
          title: <span className="line-clamp-2 break-all">{token.label}</span>,
          status: status(token),
          facts: [
            <span key="expires">
              {t("ci.tokens.expires")} <Time at={token.expiresAt} />
            </span>,
          ],
        })}
        // an ended token keeps the item, dimmed, so that every row has the same menu
        actions={(token) => [{ label: t("ci.oidc.details"), onSelect: () => setDetails(token) }, { ...revoke(token), disabled: !isLive(token, now) }]}
        empty={<Empty title={t(ciTokens.length ? "common.noMatch" : "ci.tokens.none")} />}
      />
      {more}
      {details && (
        <Dialog open onClose={() => setDetails(null)} title={details.label}>
          <Facts
            items={[
              [t("oauth.clients.status"), status(details)],
              [t("ci.tokens.col.milestone"), milestone(details)],
              [t("ci.tokens.expires"), <Time key="expires" at={details.expiresAt} full />],
              [t("ci.tokens.lastUsed"), details.lastUsedAt ? <Time key="used" at={details.lastUsedAt} full /> : <None key="used" />],
              [t("ci.tokens.prefix"), <Code key="prefix">{`${details.tokenPrefix}…`}</Code>],
            ]}
          />
        </Dialog>
      )}
      {dialog}
    </div>
  );
}
