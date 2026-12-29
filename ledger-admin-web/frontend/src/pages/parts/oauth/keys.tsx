// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import { Notice, Status } from "@/ui/status";
import { Code, CopyText, None, Time } from "@/ui/text";
import { TypedConfirm, useDetails } from "./common";
import type { KeyRequest, OAuthProps, SigningKey } from "./types";

const keyState = (key: SigningKey) => (
  <Status tone={key.state === "ACTIVE" ? "good" : key.state === "VERIFY_ONLY" ? "warn" : "neutral"}>{label("oauthKeyState", key.state)}</Status>
);

const requestState = (request: KeyRequest) => (
  <Status tone={request.fulfilledAt === null ? "info" : "good"}>{t(request.fulfilledAt === null ? "oauth.keys.requestPending" : "oauth.keys.requestFulfilled")}</Status>
);

function RotateForm({ onClose }: { onClose: () => void }) {
  const { returnTo } = useProps<OAuthProps>();
  const form = usePageForm("/oauth/keys/rotate", { note: "" }, { onSaved: onClose, hidden: { returnTo } });
  return (
    <Form form={form} save={t("oauth.keys.rotateSubmit")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
      <Field label={t("oauth.keys.rotateNote")} error={form.error("rotateNote")}>
        {(control) => <Input {...control} {...form.bind("note")} maxLength={400} />}
      </Field>
    </Form>
  );
}

export function Keys() {
  const { signingKeys, recentKeyRequests, pendingKeyRequests, jwksPreviewJson, returnTo } = useProps<OAuthProps>();
  const { Records } = useKit();
  const [rotating, setRotating] = useState(false);
  const [retiring, setRetiring] = useState<string | null>(null);
  const names = useNames();
  const requester = (request: KeyRequest) => <span title={request.requestedBy}>{names.session(request.requestedBy, request.requestedAt)}</span>;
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
      {pendingKeyRequests.length > 0 && <Notice tone="info">{t("oauth.keys.pendingNext")}</Notice>}
      <Parts inside
        parts={[
          {
            key: "keys",
            title: t("oauth.keys.listTitle"),
            count: signingKeys.length,
            content: (
              <div className="space-y-3">
                <div className="flex justify-end">
                  <Button onClick={() => setRotating(true)}>{t("oauth.keys.rotateSubmit")}</Button>
                </div>
                <Records
                  name="oauth-keys"
                  label={t("oauth.keys.title")}
                  rows={signingKeys}
                  rowKey={(key) => key.keyId}
                  columns={[
                    { key: "id", header: t("oauth.keys.id"), main: true, cell: (key) => <Code>{key.keyId}</Code> },
                    { key: "state", header: t("oauth.keys.state"), cell: keyState },
                    { key: "created", header: t("oauth.keys.created"), cell: (key) => <Time at={key.createdAt} full /> },
                    { key: "retired", header: t("oauth.keys.retired"), cell: (key) => <Time at={key.retiredAt} full /> },
                  ]}
                  item={(key) => ({ title: <Code>{key.keyId}</Code>, status: keyState(key), facts: [<span key="created">{t("oauth.keys.created")} <Time at={key.createdAt} /></span>, key.retiredAt && <span key="retired">{t("oauth.keys.retired")} <Time at={key.retiredAt} /></span>] })}
                  actions={(key) => [key.state === "VERIFY_ONLY" && { label: t("oauth.keys.retireAction"), danger: true, onSelect: () => setRetiring(key.keyId) }]}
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
                  { key: "at", header: t("oauth.keys.requestedAt"), cell: (request) => <Time at={request.requestedAt} full /> },
                  { key: "by", header: t("oauth.keys.requestedBy"), desktopOnly: true, cell: requester },
                  { key: "key", header: t("oauth.keys.newKeyId"), desktopOnly: true, cell: (request) => (request.newKeyId ? <Code>{request.newKeyId}</Code> : <None />) },
                ]}
                item={(request) => ({ title: <Code>{request.id}</Code>, status: requestState(request), facts: [<Time key="at" at={request.requestedAt} />, request.note && <span key="note" className="line-clamp-1 break-all">{request.note}</span>] })}
                actions={(request) => [{ label: t("oauth.details"), onSelect: () => details.open(request) }]}
                empty={null}
              />
            ),
          },
          {
            key: "jwks",
            title: t("oauth.keys.jwksPreview"),
            content: (
              <pre className="text-xs break-all whitespace-pre-wrap">
                <code>{JSON.stringify(JSON.parse(jwksPreviewJson), null, 2)}</code>
              </pre>
            ),
          },
        ]}
      />
      {details.dialog}
      <Dialog open={rotating} onClose={() => setRotating(false)} title={t("oauth.keys.rotateSubmit")} description={t("oauth.keys.intro")}>
        {rotating && <RotateForm onClose={() => setRotating(false)} />}
      </Dialog>
      <Dialog open={retiring !== null} onClose={() => setRetiring(null)} title={t("oauth.keys.retireTitle")} description={t("oauth.keys.retireImpact")}>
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
