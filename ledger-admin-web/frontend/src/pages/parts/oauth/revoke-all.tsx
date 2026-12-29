// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { StepUp } from "@/records/reauth";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { OAuthProps } from "./types";

function Body({ onClose }: { onClose: () => void }) {
  const { returnTo } = useProps<OAuthProps>();
  const form = usePageForm("/oauth/grants/revoke-all", { reason: "" }, { onSaved: onClose, hidden: { returnTo } });
  return (
    <StepUp>
      <Form form={form} save={t("oauth.families.revokeAllSubmit")} look="danger" extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <Field label={t("oauth.confirm.revokeAllReason")} error={form.error("revokeAllReason")}>
          {(control) => <Input {...control} {...form.bind("reason")} required maxLength={400} />}
        </Field>
      </Form>
    </StepUp>
  );
}

export function RevokeAll({ open, onClose }: { open: boolean; onClose: () => void }) {
  return (
    <Dialog open={open} onClose={onClose} title={t("oauth.confirm.revokeAllTitle")} description={t("oauth.confirm.revokeAllImpact")}>
      {open && <Body onClose={onClose} />}
    </Dialog>
  );
}
