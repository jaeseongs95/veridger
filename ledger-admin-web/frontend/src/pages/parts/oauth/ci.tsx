// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { useConfirm } from "@/ui/confirm";
import { Empty } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Status } from "@/ui/status";
import { Code, CopyText, None, TextLink, Time } from "@/ui/text";
import { useDetails } from "./common";
import type { CiToken, OAuthProps, TrustPolicy } from "./types";

export function Ci() {
  const props = useProps<OAuthProps>();
  const { ciTokens, ciTrustPolicies, projectNames, milestoneNames, returnTo } = props;
  const { Records } = useKit();
  const confirm = useConfirm();
  const tokens = useFew(ciTokens, 10, 50);
  const policies = useFew(ciTrustPolicies, 10, 50);

  const live = (token: CiToken) => !token.isRevoked && Date.parse(token.expiresAt) > Date.parse(props.now);
  const tokenState = (token: CiToken) =>
    live(token) ? (
      <Status tone="good">{t("oauth.status.live")}</Status>
    ) : (
      <Status tone={token.isRevoked ? "bad" : "neutral"}>{t(token.isRevoked ? "oauth.status.revoked" : "oauth.status.expired")}</Status>
    );
  const projectPage = (id: string) => `/projects/${encodeURIComponent(id)}/ci`;
  const project = (id: string) => (
    <span title={id}>
      <TextLink href={projectPage(id)}>{projectNames[id] ?? id}</TextLink>
    </span>
  );
  const milestone = (token: CiToken) => (token.milestoneId ? (milestoneNames[token.milestoneId] ?? token.milestoneId) : t("ci.tokens.allMilestones"));
  const policyState = (policy: TrustPolicy) => (
    <Status tone={policy.state === "ACTIVE" ? "good" : policy.state === "PAUSED" ? "warn" : "bad"}>{label("ciOidcState", policy.state)}</Status>
  );
  const permissions = (policy: TrustPolicy) =>
    [label("ciPermission", "test_upload"), policy.allowsSync && label("ciPermission", "test_sync")].filter(Boolean).join(" · ");

  const tokenDetails = useDetails<CiToken>(
    (token) => token.label,
    (token) => [
      [t("oauth.clients.status"), tokenState(token)],
      [t("col.project"), project(token.projectId)],
      [t("ci.tokens.col.milestone"), milestone(token)],
      [t("ci.tokens.expires"), <Time key="expires" at={token.expiresAt} full />],
      [t("ci.tokens.lastUsed"), token.lastUsedAt ? <Time key="used" at={token.lastUsedAt} full /> : <None key="used" />],
      [t("ci.tokens.prefix"), <Code key="prefix">{token.tokenPrefix}…</Code>],
    ],
  );
  const policyDetails = useDetails<TrustPolicy>(
    (policy) => policy.label,
    (policy) => [
      [t("oauth.clients.status"), policyState(policy)],
      [t("col.project"), project(policy.projectId)],
      [t("ci.oidc.permissions"), permissions(policy)],
      [t("ci.oidc.col.issuer"), <CopyText key="issuer" text={policy.issuer} />],
      [t("ci.oidc.col.subject"), <CopyText key="subject" text={policy.subjectPattern} />],
    ],
  );

  const revokeToken = (token: CiToken) =>
    confirm.ask({
      title: t("confirm.ciToken.title"),
      body: t("confirm.ciToken.body", token.label),
      submit: t("confirm.ciToken.submit"),
      action: "/oauth/ci/tokens/revoke",
      fields: { tokenId: token.id, returnTo },
    });
  const trustFields = (policy: TrustPolicy, state: string) => {
    // a refused change keeps the version it was made from, so it stays refused until the page is read again
    const refused = props.ciTrustStateForm;
    const version = refused?.policyId === policy.id && refused.version ? refused.version : String(policy.version);
    return { policyId: policy.id, version, state, returnTo };
  };
  // every change of the state needs a new sign-in; without one the question asks for it first
  const setState = (policy: TrustPolicy, state: "ACTIVE" | "PAUSED") => {
    if (props.stepUpVerified) {
      router.post("/oauth/ci/trust/state", trustFields(policy, state), { preserveScroll: true });
      return;
    }
    const change = state === "ACTIVE" ? "activate" : "pause";
    confirm.ask({
      title: t(`oauth.ci.${change}Title`),
      body: t(`oauth.ci.${change}Body`, policy.label),
      submit: t(`ci.oidc.${change}`),
      action: "/oauth/ci/trust/state",
      fields: trustFields(policy, state),
      sensitive: true,
      harmless: true,
    });
  };
  const revokePolicy = (policy: TrustPolicy) =>
    confirm.ask({
      title: t("confirm.oidcTrust.title"),
      body: t("confirm.oidcTrust.body", policy.label),
      submit: t("confirm.oidcTrust.submit"),
      action: "/oauth/ci/trust/state",
      fields: trustFields(policy, "REVOKED"),
      sensitive: true,
    });

  return (
    <>
      <p className="text-muted">{t("oauth.ci.summary", ciTokens.filter(live).length, ciTrustPolicies.filter((policy) => policy.state === "ACTIVE").length)}</p>
      <p className="text-sm text-muted">{t("oauth.ci.intro")}</p>
      <Parts inside
        parts={[
          {
            key: "tokens",
            title: t("ci.tokens.title"),
            count: ciTokens.length,
            content: (
              <div className="space-y-3">
                <Records
                  name="oauth-ci-tokens"
                  paged
                  label={t("ci.tokens.title")}
                  rows={tokens.shown}
                  rowKey={(token) => token.id}
                  columns={[
                    { key: "label", header: t("ci.tokens.label"), main: true, cell: (token) => token.label },
                    { key: "status", header: t("oauth.clients.status"), cell: tokenState },
                    { key: "project", header: t("col.project"), cell: (token) => project(token.projectId) },
                    { key: "milestone", header: t("ci.tokens.col.milestone"), desktopOnly: true, cell: milestone },
                    { key: "expires", header: t("ci.tokens.expires"), cell: (token) => <Time at={token.expiresAt} /> },
                    { key: "used", header: t("ci.tokens.lastUsed"), desktopOnly: true, cell: (token) => <Time at={token.lastUsedAt} /> },
                  ]}
                  item={(token) => ({
                    title: token.label,
                    status: tokenState(token),
                    facts: [projectNames[token.projectId] ?? token.projectId, milestone(token), <Time key="expires" at={token.expiresAt} />],
                  })}
                  actions={(token) => [
                    { label: t("oauth.details"), onSelect: () => tokenDetails.open(token) },
                    { label: t("col.project"), href: projectPage(token.projectId) },
                    live(token) && { label: t("ci.tokens.revokeAction"), danger: true, onSelect: () => revokeToken(token) },
                  ]}
                  empty={<Empty title={t("ci.tokens.none")} />}
                />
                {tokens.more}
              </div>
            ),
          },
          {
            key: "policies",
            title: t("ci.oidc.title"),
            count: ciTrustPolicies.length,
            content: (
              <div className="space-y-3">
                <Records
                  name="oauth-ci-policies"
                  paged
                  label={t("ci.oidc.title")}
                  rows={policies.shown}
                  rowKey={(policy) => policy.id}
                  columns={[
                    { key: "label", header: t("ci.oidc.label"), main: true, cell: (policy) => policy.label },
                    { key: "status", header: t("oauth.clients.status"), cell: policyState },
                    { key: "project", header: t("col.project"), cell: (policy) => project(policy.projectId) },
                    { key: "permissions", wrap: true, header: t("ci.oidc.permissions"), cell: permissions },
                    { key: "issuer", header: t("ci.oidc.col.issuer"), desktopOnly: true, cell: (policy) => <span className="block max-w-64 truncate" title={policy.issuer}>{policy.issuer}</span> },
                  ]}
                  item={(policy) => ({ title: policy.label, status: policyState(policy), facts: [projectNames[policy.projectId] ?? policy.projectId, permissions(policy)] })}
                  actions={(policy) => [
                    { label: t("oauth.details"), onSelect: () => policyDetails.open(policy) },
                    { label: t("col.project"), href: projectPage(policy.projectId) },
                    policy.state === "ACTIVE" && { label: t("ci.oidc.pause"), onSelect: () => setState(policy, "PAUSED") },
                    policy.state === "PAUSED" && { label: t("ci.oidc.activate"), onSelect: () => setState(policy, "ACTIVE") },
                    policy.state !== "REVOKED" && { label: t("ci.oidc.revoke"), danger: true, onSelect: () => revokePolicy(policy) },
                  ]}
                  empty={<Empty title={t("ci.oidc.none")} />}
                />
                {policies.more}
              </div>
            ),
          },
        ]}
      />
      {tokenDetails.dialog}
      {policyDetails.dialog}
      {confirm.dialog}
    </>
  );
}
