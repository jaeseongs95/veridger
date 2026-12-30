// SPDX-License-Identifier: AGPL-3.0-or-later
// The decision on a consent, and saving the permissions of one project as a preset on the way.
import { type ReactNode, type SubmitEvent, useEffect, useId, useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { holdComposingEnter } from "@/lib/ime";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { useDialogForm, useLeaveDialog } from "@/ui/dialog-state";
import { Field, Input } from "@/ui/field";
import { Notice } from "@/ui/status";

/**
 * For the `onSubmit` of a form that the browser sends itself: a second press while the first is on its way sends nothing. The
 * buttons are not disabled, because the one that was pressed has to go with the form. A page that the browser brings back from
 * its history can be sent again. `going` tells that the form is on its way.
 */
export function useSingleSubmit(): [once: (event: SubmitEvent) => void, going: boolean] {
  // the ref holds back a second press at once, the state draws it
  const sent = useRef(false);
  const [going, setGoing] = useState(false);
  useEffect(() => {
    const back = () => {
      sent.current = false;
      setGoing(false);
    };
    window.addEventListener("pageshow", back);
    return () => window.removeEventListener("pageshow", back);
  }, []);
  const once = (event: SubmitEvent) => {
    if (sent.current) event.preventDefault();
    sent.current = true;
    setGoing(true);
  };
  return [once, going];
}

/** Approve stands first: Enter in a field must never deny. */
export function ConsentDecision({ clientName, redirectHost }: { clientName: string; redirectHost: string }) {
  return (
    <div className="space-y-2 border-t pt-4">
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

interface PresetProps {
  project: string;
  /** What was typed and chosen goes along, so the page comes back with it. */
  fields: ReactNode;
  name: string;
  refusal?: string | null;
  nameError?: string;
  onClose: () => void;
}

/** A form of its own, so that Enter in the name saves the preset and never approves. */
export function PresetDialog(props: PresetProps) {
  return (
    <Dialog open onClose={props.onClose} title={t("grants.presets.editor.addTitle")} description={t("oauth.consent.presetHelp")}>
      <PresetName {...props} />
    </Dialog>
  );
}

/** Inside the dialog, which it tells about typed input so that the dialog asks before it closes over it. */
function PresetName({ project, fields, name, refusal, nameError, onClose }: PresetProps) {
  const [once, going] = useSingleSubmit();
  const leave = useLeaveDialog();
  const [typed, setTyped] = useState(name);
  // what was refused is not saved, even when it is what the page began with
  useDialogForm(typed !== name || !!refusal, going);
  // the actions are drawn outside of the form, so its button names the form that it sends
  const id = useId();
  return (
    <form id={id} method="post" action="/oauth/authorize/consent" onKeyDown={holdComposingEnter} onSubmit={once} className="grid gap-5">
      {refusal && (
        <Notice tone="bad" alert>
          {refusal}
        </Notice>
      )}
      {fields}
      <input type="hidden" name="decision" value="preset" />
      <input type="hidden" name="presetProject" value={project} />
      <Field label={t("grants.presets.field.name")} error={nameError}>
        {(control) => <Input {...control} name="presetName" defaultValue={name} onChange={(event) => setTyped(event.target.value)} required maxLength={80} placeholder={t("grants.presets.field.namePlaceholder")} />}
      </Field>
      <DialogFooter>
        <Button onClick={() => leave(onClose)} disabled={going}>
          {t("common.cancel")}
        </Button>
        <Button type="submit" form={id} look="primary" aria-busy={going}>
          {t("grants.presets.submit.add")}
        </Button>
      </DialogFooter>
    </form>
  );
}
