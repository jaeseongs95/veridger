// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { href } from "@/lib/links";
import { confirmWithPasskey } from "@/lib/passkey";
import { ButtonLink } from "@/ui/button";
import { FooterPlace } from "@/ui/dialog-footer";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { PasskeyButton } from "@/ui/passkey";
import { Notice } from "@/ui/status";

/**
 * The owner confirms the sign-in once more before a sensitive action, in the way they signed in. It counts for one action within
 * five minutes. Show it where the action is, outside of the form of the action.
 */
export function Reauth({ method, fresh, returnTo, asked }: { method: string | null; fresh: boolean; returnTo: string; /** The question around it has its own way back. */ asked?: boolean }) {
  const { csrf, reauthErrorKey } = useApp();
  const form = usePageForm("/reauth/token", { token: "" }, { hidden: { returnTo } });
  if (fresh) return <Notice tone="good" title={t("reauth.verifiedBadge")}>{t("reauth.verifiedHelp")}</Notice>;
  return (
    <section aria-label={t("reauth.title")} className="space-y-4 rounded-lg border bg-surface p-5">
      <div className="space-y-1">
        <h2 className="font-semibold">{t("reauth.title")}</h2>
        <p className="text-muted">{t("ui.reauthIntro")}</p>
      </div>
      {reauthErrorKey && (
        <Notice tone="bad" alert>
          {t(reauthErrorKey)}
        </Notice>
      )}
      {/* a step before the action, not the task of a dialog: its button stays with it */}
      {method === "token" && (
        <FooterPlace value={false}>
          <Form form={form} save={t("reauth.token.submit")} extra={asked ? false : undefined} className="max-w-100">
            <Field label={t("reauth.token.label")} error={form.error("token")}>
              {(control) => <Input {...control} {...form.bind("token")} type="password" autoComplete="current-password" required />}
            </Field>
          </Form>
        </FooterPlace>
      )}
      {method === "passkey" && (
        <PasskeyButton look="primary" className="w-fit" run={() => confirmWithPasskey(csrf).then(() => router.reload())}>
          {t("reauth.passkey.button")}
        </PasskeyButton>
      )}
      {method === "oidc" && (
        <ButtonLink look="primary" plain href={href("/reauth/oidc", { returnTo })}>
          {t("reauth.oidc.button")}
        </ButtonLink>
      )}
    </section>
  );
}

/** What a page with sensitive actions says about the sign-in of the person. */
export interface StepUpState {
  stepUpMethod?: string | null;
  stepUpVerified?: boolean;
  returnTo?: string;
}

/**
 * Shows its content once the person has confirmed the sign-in; until then it asks for it. Put the form of a sensitive action in it. A
 * refusal can use the confirmation up: the form then stays with its input, and the question stands above it again.
 */
export function StepUp({ children, asked }: { children?: ReactNode; asked?: boolean }) {
  const { stepUpMethod = null, stepUpVerified = false, returnTo = "/" } = useProps<StepUpState>();
  const [opened, setOpened] = useState(stepUpVerified);
  if (stepUpVerified && !opened) setOpened(true);
  return (
    <div className="space-y-5">
      {!stepUpVerified && <Reauth method={stepUpMethod} fresh={false} returnTo={returnTo} asked={asked} />}
      {opened && children}
    </div>
  );
}
