// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { Field } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Time } from "@/ui/text";
import { wordedDuration } from "./duration";
import { DurationInput } from "./duration-input";
import type { OAuthProps } from "./types";

/** A range of the server ("1m – 1d") in words. */
const wordedRange = (range: string) => range.split(" – ").map(wordedDuration).join(" ~ ");

function LifetimeForm() {
  const { tokenPolicyForm, tokenPolicyAccessRange, tokenPolicyRefreshRange, returnTo } = useProps<OAuthProps>();
  const { shown, ...values } = tokenPolicyForm;
  const form = usePageForm("/oauth/token-policy", values, { hidden: { shown, returnTo } });
  return (
    <Form form={form} save={t("oauth.tokenPolicy.save")}>
      <Field label={t("oauth.tokenPolicy.accessLabel")} hint={t("oauth.tokenPolicy.accessHint", wordedRange(tokenPolicyAccessRange))} error={form.error("accessTokenTtl")}>
        {(control) => <DurationInput {...control} value={String(form.data.accessTokenTtl)} onChange={(value) => form.set("accessTokenTtl", value)} units={["m", "h", "d"]} unitLabel={`${t("oauth.tokenPolicy.accessLabel")} ${t("oauth.unit.label")}`} required />}
      </Field>
      <Field label={t("oauth.tokenPolicy.refreshLabel")} hint={t("oauth.tokenPolicy.refreshHint", wordedRange(tokenPolicyRefreshRange))} error={form.error("refreshTokenTtl")}>
        {(control) => <DurationInput {...control} value={String(form.data.refreshTokenTtl)} onChange={(value) => form.set("refreshTokenTtl", value)} units={["d", "h"]} unitLabel={`${t("oauth.tokenPolicy.refreshLabel")} ${t("oauth.unit.label")}`} required />}
      </Field>
    </Form>
  );
}

function ResetForm({ onSaved }: { onSaved: () => void }) {
  const { tokenPolicyForm, resetTokenPolicyForm, returnTo } = useProps<OAuthProps>();
  // a refused reset keeps the values that it was asked for on
  const form = usePageForm("/oauth/token-policy/reset", {}, { onSaved, hidden: { shown: (resetTokenPolicyForm ?? tokenPolicyForm).shown, returnTo } });
  return <Form form={form} save={t("oauth.tokenPolicy.reset")} look="secondary" />;
}

export function TokenPolicy() {
  const { tokenPolicy } = useProps<OAuthProps>();
  const names = useNames();
  // after a reset the fields are filled again from the values of the server
  const [resets, setResets] = useState(0);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted">{t("oauth.tokenPolicy.rule")}</p>
      {tokenPolicy.overridden && tokenPolicy.updatedAt && (
        <p className="text-sm text-muted">
          {t("oauth.tokenPolicy.updatedBy", names.session(tokenPolicy.updatedBy, tokenPolicy.updatedAt))} (<Time at={tokenPolicy.updatedAt} full />)
        </p>
      )}
      <LifetimeForm key={resets} />
      {tokenPolicy.overridden && <ResetForm onSaved={() => setResets(resets + 1)} />}
    </div>
  );
}
