// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { Dialog } from "@/ui/dialog";
import { Field, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";

function RetractForm({ id, operationKey, reason, onSaved }: { id: string; operationKey: string; reason: string; onSaved: () => void }) {
  const form = usePageForm(`/verifications/${encodeURIComponent(id)}/retract`, { reason }, { onSaved, hidden: { operationKey } });
  return (
    <Form form={form} save={t("verification.retract.submit")} look="danger">
      <Field label={t("verification.retract.reason")} hint={t("verification.retract.reasonHint")} error={form.error("reason")}>
        {(control) => <Textarea {...control} {...form.bind("reason")} required minLength={10} maxLength={1000} rows={3} />}
      </Field>
    </Form>
  );
}

/** The retraction cannot be taken back, so it asks for its reason in the same step that confirms it. */
export function RetractDialog({ open, onClose, ...form }: { open: boolean; onClose: () => void; id: string; operationKey: string; reason: string }) {
  return (
    <Dialog open={open} onClose={onClose} title={t("verification.retract.title", form.id)} description={t("verification.retract.body")}>
      <RetractForm {...form} onSaved={onClose} />
    </Dialog>
  );
}
