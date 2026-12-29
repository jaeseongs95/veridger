// SPDX-License-Identifier: AGPL-3.0-or-later
// The passkeys of the owner. A session of a one-time code may only register one, so it gets no menu.
import { router } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { registerPasskey } from "@/lib/passkey";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Field, Input } from "@/ui/field";
import { Card, Disclosure, Empty, Section } from "@/ui/layout";
import { PasskeyButton } from "@/ui/passkey";
import { Notice } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
import { EntryCard } from "../entry";

interface Passkey {
  credentialId: string;
  label: string;
  fingerprint: string;
  registeredAt: string;
}

interface Props {
  passkeys: Passkey[];
  registrationOpen: boolean;
  enrolling: boolean;
  registered: boolean;
  rpId: string;
}

function Steps({ registered }: { registered: boolean }) {
  const current = registered ? 3 : 2;
  return (
    <ol aria-label={t("passkeys.add")} className="space-y-2">
      {["passkeys.step1", "passkeys.step2", "passkeys.step3"].map((key, index) => (
        <li key={key} aria-current={index + 1 === current ? "step" : undefined} className="flex items-center gap-2 text-muted aria-[current]:font-semibold aria-[current]:text-ink">
          <span className="grid size-6 shrink-0 place-content-center rounded-full border text-xs">{index + 1}</span>
          {t(key)}
          {index + 1 < current && <span className="text-good">{t("passkeys.stepDone")}</span>}
        </li>
      ))}
    </ol>
  );
}

function Register() {
  const { csrf } = useApp();
  const [name, setName] = useState(t("passkeys.defaultLabel"));
  return (
    <div className="grid max-w-100 gap-4">
      <Field label={t("passkeys.label")}>{(control) => <Input {...control} value={name} maxLength={60} onChange={(event) => setName(event.target.value)} />}</Field>
      <PasskeyButton look="primary" run={() => registerPasskey(csrf, name).then(() => location.assign("/passkeys?success"))}>
        {t("passkeys.register")}
      </PasskeyButton>
    </div>
  );
}

function List() {
  const { Records } = useKit();
  const { passkeys, enrolling } = useProps<Props>();
  const confirm = useConfirm();
  const last = passkeys.length <= 1;
  const fingerprint = (passkey: Passkey) => <CopyText text={passkey.fingerprint} />;
  return (
    <Section title={t("passkeys.list")} count={passkeys.length}>
      {!enrolling && passkeys.length === 1 && <p className="text-sm text-muted">{t("passkeys.revoke.lastBlocked")}</p>}
      <Records
        name="passkeys"
        label={t("passkeys.list")}
        rows={passkeys}
        rowKey={(passkey) => passkey.credentialId}
        columns={[
          { key: "label", header: t("passkeys.label"), main: true, cell: (passkey) => passkey.label },
          { key: "fingerprint", header: t("passkeys.fingerprint"), cell: fingerprint },
          { key: "registered", header: t("passkeys.registeredAt"), essential: true, cell: (passkey) => <Time at={passkey.registeredAt} full /> },
        ]}
        item={(passkey) => ({
          title: passkey.label,
          facts: [
            <span key="print">{fingerprint(passkey)}</span>,
            <span key="at">
              {t("passkeys.registeredAt")} <Time at={passkey.registeredAt} full />
            </span>,
          ],
        })}
        actions={
          enrolling
            ? undefined
            : (passkey) => [
                {
                  // the menu is the one of the row, so it does not say the name again
                  label: t("confirm.passkeyRevoke.action"),
                  danger: true,
                  disabled: last,
                  onSelect: () =>
                    confirm.ask({
                      title: t("confirm.passkeyRevoke.title"),
                      body: t("confirm.passkeyRevoke.body", passkey.label),
                      submit: t("confirm.passkeyRevoke.submit"),
                      action: "/passkeys/revoke",
                      fields: { credentialId: passkey.credentialId },
                    }),
                },
              ]
        }
        empty={<Empty title={t("passkeys.none")} />}
      />
      {confirm.dialog}
    </Section>
  );
}

/** Commands of the server, as they are typed there. */
const ADD_COMMAND = "ledger-server-tool passkey-code";
const REPLACE_COMMAND = `${ADD_COMMAND} --remove-existing`;

/** Why there is no registration, as many passkeys as there are; more than one is a state to repair, so the command then stands open. */
function Closed() {
  const { passkeys } = useProps<Props>();
  return (
    <div className="space-y-2">
      <p>{passkeys.length > 1 ? t("passkeys.manyRegistered", passkeys.length) : t("passkeys.onlyOne")}</p>
      <Disclosure plain open={passkeys.length > 1} title={t("passkeys.howToReplace")}>
        <div className="space-y-1">
          <p>{t("passkeys.replaceHow")}</p>
          <CopyText text={REPLACE_COMMAND} />
        </div>
      </Disclosure>
    </div>
  );
}

function Enrolment() {
  const { registered, registrationOpen, rpId } = useProps<Props>();
  return (
    <EntryCard title={t("nav.passkeys")} wide>
      <p className="text-muted">{t("passkeys.intro", rpId)}</p>
      <Steps registered={registered} />
      {registered && (
        <Notice tone="good" actions={<Button look="primary" onClick={() => router.post("/logout")}>{t("passkeys.signInNow")}</Button>}>
          {t("passkeys.registered")}
        </Notice>
      )}
      {!registered && <Notice tone={registrationOpen ? "info" : "warn"}>{registrationOpen ? t("passkeys.enrollingIntro") : <Closed />}</Notice>}
      {registrationOpen && (
        <Section title={t("passkeys.add")}>
          <Register />
        </Section>
      )}
      <List />
      {!registered && <Button onClick={() => router.post("/logout")}>{t("nav.logout")}</Button>}
    </EntryCard>
  );
}

function Managed() {
  const { Page } = useKit();
  const { registered, registrationOpen, rpId } = useProps<Props>();
  return (
    <Page title={t("nav.passkeys")} description={t("passkeys.intro", rpId)}>
      {registered && <Notice tone="good">{t("passkeys.registered")}</Notice>}
      <List />
      <Section title={t("passkeys.add")}>
        <Card>
          <div className="text-muted">
            {registrationOpen ? (
              <div className="space-y-1">
                <p>{t("passkeys.addByCode")}</p>
                <CopyText text={ADD_COMMAND} />
              </div>
            ) : (
              <Closed />
            )}
          </div>
        </Card>
      </Section>
    </Page>
  );
}

export default function PasskeysPage() {
  return useProps<Props>().enrolling ? <Enrolment /> : <Managed />;
}

PasskeysPage.withoutMenu = (props: Record<string, unknown>) => props.enrolling === true;
