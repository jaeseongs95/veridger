// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Section } from "@/ui/layout";
import { Time } from "@/ui/text";
import type { OAuthProps } from "./types";

function LifetimeForm() {
  const { tokenPolicyForm, tokenPolicyAccessRange, tokenPolicyRefreshRange, returnTo } = useProps<OAuthProps>();
  const { shown, ...values } = tokenPolicyForm;
  const form = usePageForm("/oauth/token-policy", values, { hidden: { shown, returnTo } });
  return (
    <Form form={form} save={t("oauth.tokenPolicy.save")}>
      <Field label={t("oauth.tokenPolicy.accessLabel")} hint={t("oauth.tokenPolicy.accessHint", tokenPolicyAccessRange)} error={form.error("accessTokenTtl")}>
        {(control) => <Input {...control} {...form.bind("accessTokenTtl")} required spellCheck={false} />}
      </Field>
      <Field label={t("oauth.tokenPolicy.refreshLabel")} hint={t("oauth.tokenPolicy.refreshHint", tokenPolicyRefreshRange)} error={form.error("refreshTokenTtl")}>
        {(control) => <Input {...control} {...form.bind("refreshTokenTtl")} required spellCheck={false} />}
      </Field>
    </Form>
  );
}

function ResetForm({ onSaved }: { onSaved: () => void }) {
  const { tokenPolicyForm, returnTo } = useProps<OAuthProps>();
  const form = usePageForm("/oauth/token-policy/reset", {}, { onSaved, hidden: { shown: tokenPolicyForm.shown, returnTo } });
  return <Form form={form} save={t("oauth.tokenPolicy.reset")} look="secondary" />;
}

export function TokenPolicy() {
  const { tokenPolicy } = useProps<OAuthProps>();
  const names = useNames();
  // after a reset the fields are filled again from the values of the server
  const [resets, setResets] = useState(0);
  return (
    <Section title={t("oauth.tokenPolicy.title")} description={t("oauth.tokenPolicy.rule")}>
      {tokenPolicy.overridden && tokenPolicy.updatedAt && (
        <p className="text-sm text-muted">
          {t("oauth.tokenPolicy.updatedBy", names.session(tokenPolicy.updatedBy, tokenPolicy.updatedAt))} (<Time at={tokenPolicy.updatedAt} full />)
        </p>
      )}
      <LifetimeForm key={resets} />
      {tokenPolicy.overridden && <ResetForm onSaved={() => setResets(resets + 1)} />}
    </Section>
  );
}
