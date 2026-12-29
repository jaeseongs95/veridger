// SPDX-License-Identifier: AGPL-3.0-or-later
// Changing and revoking a registered app.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { CopyText } from "@/ui/text";
import { TypedConfirm } from "./common";
import type { Client, OAuthProps } from "./types";

export type ClientChange = { type: "edit"; client: Client; shown: string } | { type: "revoke"; client: Client };

function EditForm({ client, shown, onClose }: { client: Client; shown: string; onClose: () => void }) {
  const { returnTo } = useProps<OAuthProps>();
  // `shown` is the one of the values the form was filled from, so a change made meanwhile is refused
  const form = usePageForm(
    "/oauth/clients/edit",
    { clientName: client.clientName, redirectUrisText: client.redirectUris.join("\n") },
    { onSaved: onClose, hidden: { clientId: client.clientId, shown, returnTo } },
  );
  return (
    <Form form={{ ...form, refusal: form.error("editClientId") ?? form.refusal }} save={t("oauth.edit.submit")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
      <CopyText text={client.clientId} />
      <Field label={t("oauth.register.name")} error={form.error("editClientName")}>
        {(control) => <Input {...control} {...form.bind("clientName")} required maxLength={200} />}
      </Field>
      <Field label={t("oauth.register.redirects")} hint={t("oauth.register.redirectsHint")} error={form.error("editRedirectUrisText")}>
        {(control) => <Textarea {...control} {...form.bind("redirectUrisText")} required spellCheck={false} />}
      </Field>
    </Form>
  );
}

export function ClientDialogs({ change, onClose }: { change: ClientChange | null; onClose: () => void }) {
  const { returnTo, liveFamiliesByClient } = useProps<OAuthProps>();
  return (
    <>
      <Dialog open={change?.type === "edit"} onClose={onClose} title={t("oauth.edit.title")} description={t("oauth.edit.help")}>
        {change?.type === "edit" && <EditForm client={change.client} shown={change.shown} onClose={onClose} />}
      </Dialog>
      <Dialog
        open={change?.type === "revoke"}
        onClose={onClose}
        title={t("oauth.confirm.clientTitle", change?.client.clientName ?? "")}
        description={t("oauth.confirm.clientImpact", liveFamiliesByClient[change?.client.clientId ?? ""] ?? 0)}
      >
        {change?.type === "revoke" && (
          <div className="space-y-4">
            <CopyText text={change.client.clientId} />
            <TypedConfirm
              action="/oauth/clients/revoke"
              hidden={{ clientId: change.client.clientId, returnTo }}
              field="confirmName"
              label={t("oauth.confirm.typeName")}
              expected={change.client.clientName}
              save={t("oauth.clients.revoke")}
              onClose={onClose}
            />
          </div>
        )}
      </Dialog>
    </>
  );
}
