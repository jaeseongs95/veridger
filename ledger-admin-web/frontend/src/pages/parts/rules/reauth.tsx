// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Reauth } from "@/records/reauth";
import { Field, Input } from "@/ui/field";
import { Notice } from "@/ui/status";

interface ReauthState {
  reauthMethod?: string | null;
  reauthFresh?: boolean;
  reauthReturnTo?: string;
}

/** The passkey or provider sign-in before a form that changes every project; it stands outside of that form. */
export function ReauthBefore({ required }: { required: boolean }) {
  const { reauthMethod, reauthFresh, reauthReturnTo } = useProps<ReauthState>();
  if (!required || reauthMethod === "token" || !reauthReturnTo) return null;
  return <Reauth method={reauthMethod ?? null} fresh={!!reauthFresh} returnTo={reauthReturnTo} />;
}

/** As `StepUp`, under the names a page of rules is given: the form shows once the sign-in is confirmed. A token is typed into the form itself. */
export function ReauthGate({ required, children }: { required: boolean; children: ReactNode }) {
  const { reauthMethod, reauthFresh, reauthReturnTo } = useProps<ReauthState>();
  if (!required || reauthMethod === "token" || reauthFresh || !reauthReturnTo) return children;
  return <Reauth method={reauthMethod ?? null} fresh={false} returnTo={reauthReturnTo} />;
}

/** The admin token typed into the form itself; it is sent as `reauthToken`. */
export function ReauthToken({ required, bind, error }: { required: boolean; bind: { name: string; value: string; onChange: (event: { target: { value: string } }) => void }; error?: string }) {
  const { reauthMethod, reauthFresh } = useProps<ReauthState>();
  const { reauthSpent } = useApp();
  if (!required || reauthMethod !== "token") return null;
  return (
    <div className="grid gap-3">
      {reauthSpent && (
        <Notice tone="bad" alert>
          {t("reauth.spent")}
        </Notice>
      )}
      <Notice tone={reauthFresh ? "good" : "warn"}>{t(reauthFresh ? "rules.reauth.confirmed" : "rules.reauth.required")}</Notice>
      <Field label={t("rules.reauth.tokenLabel")} hint={t("rules.reauth.tokenHint")} error={error} optional={reauthFresh}>
        {(control) => <Input {...control} {...bind} type="password" autoComplete="current-password" required={!reauthFresh} />}
      </Field>
    </div>
  );
}
