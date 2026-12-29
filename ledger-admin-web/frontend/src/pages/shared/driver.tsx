// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Card, Empty, Facts, Section } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { Code, CopyButton, CopyText, Time } from "@/ui/text";

interface Driver {
  jar: string | null;
  className: string | null;
  sha256: string | null;
  registeredAt?: string | null;
}

interface Props {
  registered?: Driver | null;
  effective: Driver;
  justRegistered: boolean;
  restartRequired: boolean;
}

function DriverCard({ title, driver, none, copy, inUse }: { title: string; driver: Driver | null | undefined; none: string; copy: string; inUse?: boolean }) {
  // the sheet of a phone is too narrow for the whole hash: its ends tell it apart, and the button copies all of it
  const { sheet } = useKit();
  const hash = (sha: string) =>
    sheet && sha.length > 24 ? (
      <span className="inline-flex items-center gap-1">
        <Code>{`${sha.slice(0, 10)}…${sha.slice(-10)}`}</Code>
        <CopyButton text={sha} label={t(copy, driver?.className)} />
      </span>
    ) : (
      <CopyText text={sha} label={t(copy, driver?.className)} />
    );
  return (
    <Section title={title} actions={inUse && <Badge tone="good">{t("driver.inUse")}</Badge>}>
      {driver?.jar ? (
        <Card>
          <Facts
            items={[
              [t("driver.jar"), <Code key="jar" className="break-all">{driver.jar}</Code>],
              [t("driver.class"), <Code key="class" className="break-all">{driver.className}</Code>],
              [t("driver.sha256"), <span key="sha">{hash(driver.sha256 ?? "")}</span>],
              !!driver.registeredAt && [t("driver.registeredAt"), <Time key="at" at={driver.registeredAt} full />],
            ]}
          />
        </Card>
      ) : (
        <Empty title={none} />
      )}
    </Section>
  );
}

function RegisterDialog({ onClose }: { onClose: () => void }) {
  const form = usePageForm("/driver", { jar: "", className: "" }, { onSaved: onClose });
  return (
    <Dialog open onClose={onClose} title={t("driver.register")} description={t("driver.hint")}>
      <Form form={form} save={t("driver.submit")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <Field label={t("driver.jar.label")} error={form.error("jar")}>
          {(control) => <Input {...control} {...form.bind("jar")} spellCheck={false} required />}
        </Field>
        <Field label={t("driver.class.label")} error={form.error("className")}>
          {(control) => <Input {...control} {...form.bind("className")} spellCheck={false} required />}
        </Field>
      </Form>
    </Dialog>
  );
}

export default function DriverPage() {
  const { Page } = useKit();
  const { registered, effective, justRegistered, restartRequired } = useProps<Props>();
  const { console } = useApp();
  const [open, setOpen] = useState(false);
  // the server asks for a restart exactly when the registered driver is not the one in use
  const same = !!registered?.jar && !restartRequired;
  return (
    <Page title={t("nav.driver")} description={t("driver.intro")} primary={{ label: t("driver.register"), icon: <Plus />, onSelect: () => setOpen(true) }}>
      {!console && <Notice tone="warn">{t("setup.notice")}</Notice>}
      {justRegistered && <Notice tone="good">{t("driver.registered")}</Notice>}
      {restartRequired && <Notice tone="warn">{t("driver.restartRequired")}</Notice>}
      {same ? (
        <DriverCard title={t("driver.registeredFile")} driver={registered} none={t("driver.none")} copy="driver.copyEffectiveSha256" inUse />
      ) : (
        <div className="grid gap-5 lg:grid-cols-2">
          <DriverCard title={t("driver.registeredFile")} driver={registered} none={t("driver.none")} copy="driver.copyRegisteredSha256" />
          <DriverCard title={t("driver.effective")} driver={effective} none={t("driver.noneInUse")} copy="driver.copyEffectiveSha256" />
        </div>
      )}
      {open && <RegisterDialog onClose={() => setOpen(false)} />}
    </Page>
  );
}
