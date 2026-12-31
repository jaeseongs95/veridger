// SPDX-License-Identifier: AGPL-3.0-or-later
import { RotateCw } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { Parts } from "@/ui/parts";
import { Notice, Status } from "@/ui/status";
import { Code, CopyButton, CopyText, None, Time } from "@/ui/text";
import { TypedConfirm, useDetails } from "./common";
import type { KeyRequest, OAuthProps, SigningKey } from "./types";

const keyState = (key: SigningKey) => (
  <Status tone={key.state === "ACTIVE" ? "good" : key.state === "VERIFY_ONLY" ? "warn" : "neutral"}>
    {label("oauthKeyState", key.state)}
  </Status>
);

const requestState = (request: KeyRequest) => (
  <Status tone={request.fulfilledAt === null ? "info" : "good"}>
    {t(request.fulfilledAt === null ? "oauth.keys.requestPending" : "oauth.keys.requestFulfilled")}
  </Status>
);

function RotateForm({ onClose }: { onClose: () => void }) {
  const { returnTo } = useProps<OAuthProps>();
  const form = usePageForm("/oauth/keys/rotate", { note: "" }, { onSaved: onClose, hidden: { returnTo } });
  return (
    <Form form={form} save={t("oauth.keys.rotateSubmit")}>
      <Field label={t("oauth.keys.rotateNote")} error={form.error("rotateNote")}>
        {(control) => <Input {...control} {...form.bind("note")} maxLength={400} />}
      </Field>
    </Form>
  );
}

/** The rotation is asked for from the head of the page, beside the name of the keys. */
export function useRotateKey(): { action: Action; dialog: ReactNode } {
  const [rotating, setRotating] = useState(false);
  return {
    action: { label: t("oauth.keys.rotateSubmit"), icon: <RotateCw />, onSelect: () => setRotating(true) },
    dialog: (
      <Dialog open={rotating} onClose={() => setRotating(false)} title={t("oauth.keys.rotateSubmit")} description={t("oauth.keys.intro")}>
        {rotating && <RotateForm onClose={() => setRotating(false)} />}
      </Dialog>
    ),
  };
}

/** The key set laid out to be read; a text that is no JSON is shown as the server wrote it. */
function readable(json: string): string {
  try {
    return JSON.stringify(JSON.parse(json), null, 2);
  } catch (failure) {
    console.error("the preview of the key set could not be read as JSON", failure);
    return json;
  }
}

export function Keys() {
  const { signingKeys, recentKeyRequests, pendingKeyRequests, jwksPreviewJson, returnTo } = useProps<OAuthProps>();
  const { Records } = useKit();
  const jwks = readable(jwksPreviewJson);
  const [retiring, setRetiring] = useState<string | null>(null);
  const names = useNames();
  const requester = (request: KeyRequest) => (
    <span title={request.requestedBy}>{names.session(request.requestedBy, request.requestedAt)}</span>
  );
  const details = useDetails<KeyRequest>(
    (request) => request.id,
    (request) => [
      [t("oauth.keys.requestStatus"), requestState(request)],
      [t("oauth.keys.requestedAt"), <Time key="at" at={request.requestedAt} full />],
      [t("oauth.keys.requestedBy"), requester(request)],
      [t("oauth.keys.rotateNote"), request.note ?? <None key="note" />],
      [t("oauth.keys.newKeyId"), request.newKeyId ? <CopyText key="key" text={request.newKeyId} /> : <None key="key" />],
    ],
  );
  return (
    <>
      <Parts inside
        parts={[
          {
            key: "keys",
            title: t("oauth.keys.listTitle"),
            count: signingKeys.length,
            content: (
              <div className="space-y-3">
                {/* only beside the keys: it is about them, and on every tab it pushed their content down */}
                {pendingKeyRequests.length > 0 && <Notice tone="info">{t("oauth.keys.pendingNext")}</Notice>}
                <Records
                  name="oauth-keys"
                  label={t("oauth.keys.title")}
                  rows={signingKeys}
                  rowKey={(key) => key.keyId}
                  columns={[
                    { key: "id", header: t("oauth.keys.id"), main: true, cell: (key) => <Code>{key.keyId}</Code> },
                    { key: "state", header: t("oauth.keys.state"), cell: keyState },
                    { key: "created", header: t("oauth.keys.created"), essential: true, cell: (key) => <Time at={key.createdAt} /> },
                    { key: "retired", header: t("oauth.keys.retired"), essential: true, cell: (key) => <Time at={key.retiredAt} /> },
                  ]}
                  item={(key) => ({
                    title: <Code>{key.keyId}</Code>,
                    status: keyState(key),
                    facts: [
                      <span key="created">
                        {t("oauth.keys.created")} <Time at={key.createdAt} full />
                      </span>,
                      key.retiredAt && (
                        <span key="retired">
                          {t("oauth.keys.retired")} <Time at={key.retiredAt} full />
                        </span>
                      ),
                    ],
                  })}
                  actions={(key) => [
                    key.state === "VERIFY_ONLY" && {
                      label: t("oauth.keys.retireAction"),
                      danger: true,
                      onSelect: () => setRetiring(key.keyId),
                    },
                  ]}
                  empty={<Empty title={t("oauth.keys.none")} />}
                />
              </div>
            ),
          },
          recentKeyRequests.length > 0 && {
            key: "requests",
            title: t("oauth.keys.requestsTitle"),
            count: recentKeyRequests.length,
            content: (
              <Records
                name="oauth-key-requests"
                label={t("oauth.keys.requestsTitle")}
                rows={recentKeyRequests}
                rowKey={(request) => request.id}
                columns={[
                  { key: "id", header: t("col.id"), main: true, cell: (request) => <Code>{request.id}</Code> },
                  { key: "status", header: t("oauth.keys.requestStatus"), cell: requestState },
                  {
                    key: "at",
                    header: t("oauth.keys.requestedAt"),
                    essential: true,
                    cell: (request) => <Time at={request.requestedAt} full />,
                  },
                  // left out from the end only when the list has no room for them
                  { key: "by", header: t("oauth.keys.requestedBy"), cell: requester },
                  {
                    key: "key",
                    header: t("oauth.keys.newKeyId"),
                    cell: (request) => (request.newKeyId ? <Code>{request.newKeyId}</Code> : <None />),
                  },
                  {
                    key: "note",
                    header: t("oauth.keys.note"),
                    cell: (request) =>
                      request.note ? <span className="block w-max max-w-56 whitespace-normal break-words">{request.note}</span> : <None />,
                  },
                ]}
                item={(request) => ({
                  title: <Code>{request.id}</Code>,
                  status: requestState(request),
                  facts: [
                    <Time key="at" at={request.requestedAt} full />,
                    request.note && (
                      <span key="note" className="break-all">
                        {request.note}
                      </span>
                    ),
                  ],
                })}
                actions={(request) => [{ label: t("oauth.details"), onSelect: () => details.open(request) }]}
                empty={null}
              />
            ),
          },
          {
            key: "jwks",
            title: t("oauth.keys.jwksPreview"),
            content: (
              <div className="space-y-2">
                <div className="flex items-center justify-end gap-1 text-sm text-muted">
                  {t("oauth.keys.copyJwks")}
                  <CopyButton text={jwks} label={t("oauth.keys.copyJwks")} />
                </div>
                <pre className="text-xs break-all whitespace-pre-wrap">
                  <code>{jwks}</code>
                </pre>
              </div>
            ),
          },
        ]}
      />
      {details.dialog}
      <Dialog
        open={retiring !== null}
        onClose={() => setRetiring(null)}
        title={t("oauth.keys.retireTitle")}
        description={t("oauth.keys.retireImpact")}
      >
        {retiring !== null && (
          <TypedConfirm
            action="/oauth/keys/retire"
            hidden={{ keyId: retiring, returnTo }}
            field="confirmKeyId"
            label={t("oauth.keys.confirmTypeId")}
            expected={retiring}
            save={t("oauth.keys.retireSubmit")}
            onClose={() => setRetiring(null)}
          />
        )}
      </Dialog>
    </>
  );
}
