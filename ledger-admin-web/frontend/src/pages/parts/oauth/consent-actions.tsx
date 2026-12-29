// SPDX-License-Identifier: AGPL-3.0-or-later
// The decision on a consent, and saving the permissions of one project as a preset on the way.
import type { ReactNode } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Notice } from "@/ui/status";

/** Approve stands first: Enter in a field must never deny. */
export function ConsentDecision({ clientName, redirectHost }: { clientName: string; redirectHost: string }) {
  return (
    <div className="sticky bottom-0 space-y-2 border-t bg-surface py-3">
      <p id="oauth-consent-summary" className="text-sm">
        {t("oauth.consent.actionSummary", clientName, redirectHost)}
      </p>
      <div className="flex flex-wrap gap-2">
        <Button type="submit" look="primary" name="decision" value="approve" aria-describedby="oauth-consent-summary">
          {t("oauth.consent.approveHost", redirectHost)}
        </Button>
        <Button type="submit" name="decision" value="deny" formNoValidate>
          {t("oauth.consent.deny")}
        </Button>
      </div>
    </div>
  );
}

/** A form of its own, so that Enter in the name saves the preset and never approves. */
export function PresetDialog({
  project,
  fields,
  name,
  refusal,
  nameError,
  onClose,
}: {
  project: string;
  /** What was typed and chosen goes along, so the page comes back with it. */
  fields: ReactNode;
  name: string;
  refusal?: string | null;
  nameError?: string;
  onClose: () => void;
}) {
  return (
    <Dialog open onClose={onClose} title={t("grants.presets.editor.addTitle")} description={t("oauth.consent.presetHelp")}>
      <form method="post" action="/oauth/authorize/consent" className="grid gap-5">
        {refusal && (
          <Notice tone="bad" alert>
            {refusal}
          </Notice>
        )}
        {fields}
        <input type="hidden" name="decision" value="preset" />
        <input type="hidden" name="presetProject" value={project} />
        <Field label={t("grants.presets.field.name")} error={nameError}>
          {(control) => <Input {...control} name="presetName" defaultValue={name} required maxLength={80} placeholder={t("grants.presets.field.namePlaceholder")} />}
        </Field>
        <div className="flex gap-2">
          <Button type="submit" look="primary">
            {t("grants.presets.submit.add")}
          </Button>
          <Button onClick={onClose}>{t("common.cancel")}</Button>
        </div>
      </form>
    </Dialog>
  );
}
