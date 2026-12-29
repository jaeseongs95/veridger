// SPDX-License-Identifier: AGPL-3.0-or-later
// Registering an app by hand, and the credentials that are shown once.
import { Plus } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { useOnce } from "@/lib/once";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Choice, Field, FieldGroup, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { Notice } from "@/ui/status";
import { CopyText } from "@/ui/text";
import type { OAuthProps } from "./types";

function RegisterForm({ onClose }: { onClose: () => void }) {
  const { manualClientForm, authMethods, returnTo } = useProps<OAuthProps>();
  const form = usePageForm("/oauth/clients", { ...manualClientForm }, { onSaved: onClose, hidden: { returnTo } });
  return (
    <Form form={form} save={t("oauth.register.submit")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
      <Field label={t("oauth.register.name")} error={form.error("clientName")}>
        {(control) => <Input {...control} {...form.bind("clientName")} required maxLength={200} />}
      </Field>
      <Field label={t("oauth.register.redirects")} hint={t("oauth.register.redirectsHint")} error={form.error("redirectUrisText")}>
        {(control) => <Textarea {...control} {...form.bind("redirectUrisText")} required spellCheck={false} />}
      </Field>
      <FieldGroup legend={t("oauth.register.authMethod")} error={form.error("authMethod")}>
        {authMethods.map((method) => {
          const value = method.toLowerCase();
          return (
            <Choice
              key={method}
              type="radio"
              name="authMethod"
              value={value}
              checked={form.data.authMethod === value}
              onChange={() => form.set("authMethod", value)}
              label={label("oauthAuthMethod", value)}
              hint={label("oauthAuthMethodHelp", value)}
            />
          );
        })}
      </FieldGroup>
    </Form>
  );
}

export function useRegisterClient(): { open: () => void; action: Action; dialog: ReactNode } {
  const { oauthEnabled } = useProps<OAuthProps>();
  const [shown, setShown] = useState(false);
  const open = () => setShown(true);
  return {
    open,
    action: { label: t("oauth.register.title"), icon: <Plus />, onSelect: open },
    dialog: (
      <Dialog open={shown} onClose={() => setShown(false)} title={t("oauth.register.title")} description={t(oauthEnabled ? "oauth.register.help" : "oauth.enable.preRegister")}>
        {shown && <RegisterForm onClose={() => setShown(false)} />}
      </Dialog>
    ),
  };
}

// one function for all renders, so the notice takes the focus only when it appears
const takeFocus = (element: HTMLDivElement | null) => element?.focus({ preventScroll: true });

export function CreatedClient() {
  const { value: created, forget } = useOnce<NonNullable<OAuthProps["createdOAuthClient"]>>("createdOAuthClient");
  // kept per client, so the next secret starts unchecked
  const [savedFor, setSavedFor] = useState<string | null>(null);
  if (!created) return null;
  const leave = () => {
    forget();
    document.getElementById("main")?.focus({ preventScroll: true });
  };
  const secret = created.clientSecret;
  const saved = savedFor === created.clientId;
  return (
    <div ref={takeFocus} tabIndex={-1}>
      <Notice tone="warn" alert title={t("oauth.created.title")}>
        <div className="space-y-3 pt-1">
          <Facts
            items={[
              [t("oauth.clients.name"), created.clientName],
              [t("oauth.clients.id"), <CopyText key="id" text={created.clientId} />],
              secret !== null && [t("oauth.created.clientSecret"), <CopyText key="secret" text={secret} name={t("oauth.created.clientSecret")} />],
            ]}
          />
          {secret !== null && <p className="font-medium">{t("oauth.created.secretWarning")}</p>}
          <div className="flex flex-wrap items-center gap-4">
            {secret !== null && <Choice label={t("oauth.created.saved")} checked={saved} onChange={(event) => setSavedFor(event.target.checked ? created.clientId : null)} />}
            <Button onClick={leave} disabled={secret !== null && !saved}>
              {t("common.close")}
            </Button>
          </div>
        </div>
      </Notice>
    </div>
  );
}
