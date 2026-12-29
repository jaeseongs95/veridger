// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { cx } from "@/ui/cx";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Empty, Facts } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { useFew } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";
import { useNarrowed } from "./narrow";
import { PermissionBadges, Subject } from "./policy-cells";
import { type CiProps, ciPath, type Policy } from "./types";

const permissions = (policy: Policy) => [label("ciPermission", "test_upload"), policy.allowsSync && label("ciPermission", "test_sync")].filter(Boolean).join(" · ");
const state = (policy: Policy) => <Status state={policy.state} tone={policy.state === "ACTIVE" ? "good" : undefined}>{label("ciOidcState", policy.state)}</Status>;

function Details({ policy, onClose }: { policy: Policy; onClose: () => void }) {
  const { policyRulesText } = useProps<CiProps>();
  const rules = policyRulesText[policy.id];
  return (
    <Dialog open onClose={onClose} title={policy.label}>
      <Facts
        items={[
          [t("oauth.clients.status"), state(policy)],
          [t("ci.oidc.permissions"), permissions(policy)],
          [t("ci.oidc.col.issuer"), <Code className="break-all">{policy.issuer}</Code>],
          [t("ci.oidc.col.subject"), <Code className="break-all">{policy.subjectPattern}</Code>],
          [t("ci.oidc.audience"), <Code className="break-all">{policy.audience}</Code>],
          [t("ci.oidc.col.claimRules"), rules ? <Code className="block break-all whitespace-pre-wrap">{rules}</Code> : <None />],
          !!policy.refClaim && [t("ci.oidc.refClaim"), <Code>{policy.refClaim}</Code>],
          !!policy.commitClaim && [t("ci.oidc.commitClaim"), <Code>{policy.commitClaim}</Code>],
          policy.allowsPrivateJwks && [t("ci.oidc.allowPrivateJwks"), t("common.yes")],
        ]}
      />
    </Dialog>
  );
}

export function Policies({ add }: { add: () => void }) {
  const { projectId, oidcPolicies, refusedPolicyId, refusedVersion } = useProps<CiProps>();
  const { Records, touch } = useKit();
  const { ask, dialog } = useConfirm();
  const [details, setDetails] = useState<Policy | null>(null);
  const { rows, bar } = useNarrowed(oidcPolicies, {
    text: (policy) => `${policy.label} ${policy.issuer} ${policy.subjectPattern}`,
    choice: { label: t("oauth.clients.status"), of: (policy) => policy.state, options: ["ACTIVE", "PAUSED", "REVOKED"].map((one) => ({ value: one, label: label("ciOidcState", one) })) },
  });
  const { shown, more } = useFew(rows);
  const path = `${ciPath(projectId)}/trust/state`;
  // a refused policy keeps the version it showed
  const fields = (policy: Policy, next: string) => ({
    policyId: policy.id,
    version: refusedPolicyId === policy.id ? (refusedVersion ?? "") : String(policy.version),
    state: next,
  });
  // the server asks for a new sign-in for every change of a policy's state
  const change = (policy: Policy, key: string, next: string, body: string): Action => ({
    label: t(key),
    onSelect: () => ask({ title: t(key), body: t(body, policy.label), submit: t(key), action: path, fields: fields(policy, next), sensitive: true, harmless: true }),
  });
  const actions = (policy: Policy): (Action | false)[] => [
    { label: t("ci.oidc.details"), onSelect: () => setDetails(policy) },
    policy.state === "ACTIVE" && change(policy, "ci.oidc.pause", "PAUSED", "ci.oidc.pauseConfirm"),
    policy.state === "PAUSED" && change(policy, "ci.oidc.activate", "ACTIVE", "ci.oidc.activateConfirm"),
    // a revoked policy keeps the item, dimmed, so that every row has the same menu
    {
      label: t("ci.oidc.revoke"),
      danger: true,
      disabled: policy.state === "REVOKED",
      onSelect: () =>
        ask({
          title: t("confirm.oidcTrust.title"),
          body: t("confirm.oidcTrust.body", policy.label),
          submit: t("confirm.oidcTrust.submit"),
          action: path,
          fields: fields(policy, "REVOKED"),
          sensitive: true,
        }),
    },
  ];
  // on a narrow screen a long name takes two lines
  const name = (policy: Policy) => (
    <button type="button" aria-haspopup="dialog" onClick={() => setDetails(policy)} className={cx("text-left underline-offset-3 hover:underline", touch ? "min-h-11" : "min-h-6")}>
      <span className={cx(touch && "line-clamp-2 break-all")}>{policy.label}</span>
    </button>
  );
  return (
    <div className="space-y-3">
      <div className="flex justify-end">
        <Button look="primary" icon={<Plus />} onClick={add}>
          {t("ci.oidc.add")}
        </Button>
      </div>
      {bar}
      <Records
        name="ci-policies"
        paged
        label={t("ci.oidc.title")}
        rows={shown}
        rowKey={(policy) => policy.id}
        columns={[
          { key: "label", header: t("ci.oidc.label"), main: true, cell: name },
          { key: "status", header: t("oauth.clients.status"), essential: true, cell: state },
          { key: "permissions", header: t("ci.oidc.permissions"), cell: (policy) => <PermissionBadges sync={policy.allowsSync} /> },
          // the subject pattern tells the policies apart; the issuer, the audience and the rules are in the details
          { key: "subject", header: t("ci.oidc.col.subject"), essential: true, cell: (policy) => <Subject text={policy.subjectPattern} /> },
        ]}
        item={(policy) => ({ title: name(policy), status: state(policy), facts: [<PermissionBadges key="may" sync={policy.allowsSync} />] })}
        actions={actions}
        empty={<Empty title={t(oidcPolicies.length ? "common.noMatch" : "ci.oidc.none")} />}
      />
      {more}
      {details && <Details policy={details} onClose={() => setDetails(null)} />}
      {dialog}
    </div>
  );
}
