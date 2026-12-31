// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { StepUp } from "@/records/reauth";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Select, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Badge } from "@/ui/status";
import { wordedDuration } from "./duration";
import { DurationInput } from "./duration-input";
import type { OAuthProps } from "./types";

const Group = ({ legend, children }: { legend: string; children: ReactNode }) => (
  <fieldset className="mt-2">
    <legend className="mb-3 text-md font-semibold">{legend}</legend>
    <div className="grid gap-4">{children}</div>
  </fieldset>
);

export function RuntimeForm() {
  const { settingForm, yamlCeiling: ceiling, ceilingPruneRetentionText, returnTo, formErrorCode } = useProps<OAuthProps>();
  const { shown, ...values } = settingForm;
  // only some changes need a new sign-in, and the server says which: it is asked for after a save that was refused for it
  const [gate, setGate] = useState<"closed" | "watching" | "open">("closed");
  const form = usePageForm("/oauth/settings", values, { hidden: { shown, returnTo }, onSaved: () => setGate("closed") });
  const refusedForSignIn = !!form.refusal && formErrorCode === "REAUTH_REQUIRED";
  if (gate === "watching" && refusedForSignIn && !form.busy) setGate("open");
  if (gate === "open" && form.refusal && !refusedForSignIn) setGate("closed");
  const save: typeof form.submit = (event) => {
    if (gate === "closed") setGate("watching");
    form.submit(event);
  };
  // a choice above the ceiling is not offered, except when it is the present one
  const states = ["ON", "PAUSED", "OFF"].filter((value) => value !== "ON" || ceiling.enabled || form.data.opState === value);
  const dcr = [
    { value: "", label: t("oauth.settings.useCeiling") },
    ...(ceiling.dcrEnabled || form.data.dcrEnabled === "true" ? [{ value: "true", label: t("oauth.status.on") }] : []),
    { value: "false", label: t("oauth.status.off") },
  ];
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <Badge>{t("oauth.settings.ceilingBadge")}</Badge>
        <p className="basis-full text-sm text-muted">{t("oauth.settings.intro")}</p>
      </div>
      {/* a long page: the save button stays in view, except on a low screen, where it would cover the fields */}
      <Form
        form={{ ...form, submit: save }}
        save={t("oauth.settings.save")}
        className="sm:[@media(min-height:501px)]:[&_*]:scroll-mb-20 sm:[@media(min-height:501px)]:[&>div:last-child]:sticky sm:[&>div:last-child]:bottom-0 sm:[&>div:last-child]:border-t sm:[&>div:last-child]:bg-surface sm:[&>div:last-child]:py-3"
      >
        <Group legend={t("oauth.settings.group.state")}>
          <Field label={t("oauth.settings.opState")} hint={t("oauth.settings.opStateHint")} error={form.error("opState")}>
            {(control) => (
              <Select
                {...control}
                {...form.bind("opState")}
                options={states.map((value) => ({ value, label: t(`oauth.opState.${value}`) }))}
              />
            )}
          </Field>
        </Group>
        <Group legend={t("oauth.settings.group.dcr")}>
          <Field label={t("oauth.settings.dcrEnabled")} error={form.error("dcrEnabled")}>
            {(control) => <Select {...control} {...form.bind("dcrEnabled")} options={dcr} />}
          </Field>
          <Field
            optional
            label={t("oauth.settings.dcrMaxClients")}
            hint={t("oauth.settings.dcrMaxHint", ceiling.dcrMaxClients)}
            error={form.error("dcrMaxClients")}
          >
            {(control) => (
              <Input {...control} {...form.bind("dcrMaxClients")} type="number" inputMode="numeric" min={1} max={ceiling.dcrMaxClients} />
            )}
          </Field>
          <Field
            optional
            label={t("oauth.settings.dcrRedirectHosts")}
            hint={t("oauth.settings.dcrRedirectHostsHint")}
            error={form.error("dcrRedirectHostsText")}
          >
            {(control) => <Textarea {...control} {...form.bind("dcrRedirectHostsText")} spellCheck={false} rows={3} />}
          </Field>
        </Group>
        <Group legend={t("oauth.settings.group.cleanup")}>
          <Field
            optional
            label={t("oauth.settings.pruneRetention")}
            hint={t("oauth.settings.pruneRetentionHint", wordedDuration(ceilingPruneRetentionText))}
            error={form.error("pruneRetention")}
          >
            {(control) => (
              <DurationInput
                {...control}
                value={String(form.data.pruneRetention)}
                onChange={(value) => form.set("pruneRetention", value)}
                units={["d", "h", "m"]}
                unitLabel={`${t("oauth.settings.pruneRetention")} ${t("oauth.unit.label")}`}
              />
            )}
          </Field>
        </Group>
      </Form>
      <Dialog open={gate === "open"} onClose={() => setGate("closed")} title={t("oauth.settings.save")}>
        <StepUp>
          <Button look="primary" onClick={() => form.submit()} disabled={form.busy} aria-busy={form.busy}>
            {t("oauth.settings.save")}
          </Button>
        </StepUp>
      </Dialog>
    </div>
  );
}
