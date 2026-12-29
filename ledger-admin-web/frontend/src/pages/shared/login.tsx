// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { signInWithPasskey } from "@/lib/passkey";
import { ButtonLink } from "@/ui/button";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Disclosure } from "@/ui/layout";
import { PasskeyButton } from "@/ui/passkey";
import { Notice } from "@/ui/status";
import { Entry, EntryCard } from "../entry";

interface Props {
  providers: { id: string; name: string }[];
  passkeySignIn: boolean;
  tokenSignIn: boolean;
  enrollment: boolean;
  setupMode: boolean;
  errorKey: string | null;
  loggedOut: boolean;
}

function TokenForm() {
  const form = usePageForm("/login", { token: "" }, { hidden: { username: "owner" } });
  return (
    <Form form={form} save={t("login.submit")} className="[&_button]:w-full">
      <Field id="token" label={t("login.token")}>{(control) => <Input {...control} {...form.bind("token")} type="password" autoComplete="current-password" required autoFocus />}</Field>
    </Form>
  );
}

function CodeForm() {
  const form = usePageForm("/login/ott", { token: "" });
  return (
    <Form form={form} save={t("login.code.submit")} look="secondary">
      <Field label={t("login.code")} hint={t("login.code.help")}>
        {(control) => <Input {...control} {...form.bind("token")} autoComplete="one-time-code" enterKeyHint="go" spellCheck={false} required />}
      </Field>
    </Form>
  );
}

export default function LoginPage() {
  const { app, providers, passkeySignIn, tokenSignIn, enrollment, setupMode, errorKey, loggedOut } = useProps<Props>();
  return (
    <EntryCard title={t("login.title")}>
      {errorKey && (
        <Notice tone="bad" alert>
          {t(errorKey)}
        </Notice>
      )}
      {loggedOut && <Notice tone="good">{t("login.loggedOut")}</Notice>}
      {setupMode && <Notice tone="warn">{t("login.setup")}</Notice>}
      {passkeySignIn && (
        <PasskeyButton look={tokenSignIn ? "secondary" : "primary"} className="w-full" run={() => signInWithPasskey(app.csrf).then((page) => location.assign(page))}>
          {t("login.passkey")}
        </PasskeyButton>
      )}
      {tokenSignIn && <TokenForm />}
      {providers.length > 0 && (
        <section aria-label={t("login.providers")} className="space-y-2">
          <p className="text-sm text-muted">{t("login.providers")}</p>
          {providers.map((provider) => (
            <ButtonLink key={provider.id} plain href={`/oauth2/authorization/${encodeURIComponent(provider.id)}`} className="w-full">
              {t("login.oidc", provider.name)}
            </ButtonLink>
          ))}
        </section>
      )}
      {enrollment && (
        <Disclosure plain title={t("login.code.title")} open={errorKey !== null}>
          <CodeForm />
        </Disclosure>
      )}
    </EntryCard>
  );
}

LoginPage.layout = Entry;
