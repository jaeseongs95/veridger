// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Choice, Field, FieldGroup, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { type CiProps, ciPath } from "./types";

const LEGEND = "gap-4 [&>legend]:text-md [&>legend]:font-semibold";

export function PolicyForm({ onSaved }: { onSaved: () => void }) {
  const { projectId, policyForm, defaultAudience, limits } = useProps<CiProps>();
  const form = usePageForm(
    `${ciPath(projectId)}/trust`,
    {
      label: policyForm.label ?? "",
      issuer: policyForm.issuer ?? "",
      audience: policyForm.audience ?? "",
      subjectPattern: policyForm.subjectPattern ?? "",
      claimRulesText: policyForm.claimRulesText ?? "",
      refClaim: policyForm.refClaim ?? "",
      commitClaim: policyForm.commitClaim ?? "",
      allowSync: policyForm.allowSync,
      allowPrivateJwks: policyForm.allowPrivateJwks,
    },
    { onSaved, hidden: { policyId: policyForm.policyId ?? "", version: policyForm.version ?? "" } },
  );
  const text = (name: "label" | "issuer" | "audience" | "subjectPattern" | "refClaim" | "commitClaim", key: string, max: number, options: { error?: string; hint?: string; optional?: boolean; url?: boolean } = {}) => (
    <Field label={t(key)} hint={options.hint} error={form.error(options.error ?? name)}>
      {(control) => <Input {...control} {...form.bind(name)} type={options.url ? "url" : "text"} required={!options.optional} maxLength={max} spellCheck={false} />}
    </Field>
  );
  return (
    <Form form={form} save={t("ci.oidc.save")}>
      {text("label", "ci.oidc.label", limits.oidcLabel, { error: "policyLabel" })}
      <FieldGroup legend={t("ci.oidc.group.identity")} className={LEGEND}>
        {text("issuer", "ci.oidc.issuer", 500, { url: true })}
        {text("audience", "ci.oidc.audience", 300, { hint: t("ci.oidc.audienceHint", defaultAudience) })}
        {text("subjectPattern", "ci.oidc.subject", 500, { hint: t("ci.oidc.subjectHint") })}
        <Field label={t("ci.oidc.claimRules")} hint={t("ci.oidc.claimRulesHint")} error={form.error("claimRulesText")}>
          {(control) => <Textarea {...control} {...form.bind("claimRulesText")} spellCheck={false} />}
        </Field>
      </FieldGroup>
      <FieldGroup legend={t("ci.oidc.group.metadata")} className={`${LEGEND} border-t pt-4`}>
        {text("refClaim", "ci.oidc.refClaim", limits.oidcClaimName, { optional: true })}
        {text("commitClaim", "ci.oidc.commitClaim", limits.oidcClaimName, { optional: true })}
      </FieldGroup>
      <FieldGroup legend={t("ci.oidc.permissions")} className="border-t pt-4 [&>legend]:text-md [&>legend]:font-semibold">
        <div>
          <Choice label={t("ci.oidc.allowSync")} {...form.check("allowSync")} aria-invalid={form.error("allowSync") ? true : undefined} />
          {form.error("allowSync") && <p className="text-sm text-bad">{form.error("allowSync")}</p>}
          <Choice label={t("ci.oidc.allowPrivateJwks")} {...form.check("allowPrivateJwks")} />
        </div>
      </FieldGroup>
    </Form>
  );
}
