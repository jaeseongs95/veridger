// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import type { Refusal } from "@/lib/types";
import { useNarrowed } from "@/pages/parts/ci/narrow";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Empty, Section } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Notice } from "@/ui/status";
import { Code, Time } from "@/ui/text";

interface ActiveSession {
  familyId: string;
  shortId: string;
  signInMethod: string;
  clientFamily: string;
  createdAt: string;
  lastSeenAt: string;
  effectiveExpiresAt: string;
  current: boolean;
}

interface Props extends Refusal {
  policy: { updatedBy: string | null; updatedAt: string | null };
  activeSessions: ActiveSession[];
  policyForm: { ttlValue: string; ttlUnit: string; shown: string };
  ttlDisplayValue: string;
  ttlDisplayUnitKey: string;
  maxMinutes: number;
}

/** Sessions on one page. */
const SESSION_ROWS = 20;

/** The server writes "Other / Other" when it cannot tell the browser and the system apart. */
const device = (family: string) => (family === "Other / Other" ? t("sessions.device.unknown") : family);

function PolicyDialog({ onClose }: { onClose: () => void }) {
  const { policy, policyForm, maxMinutes } = useProps<Props>();
  const names = useNames();
  const form = usePageForm("/sessions/policy", { ttlValue: policyForm.ttlValue, ttlUnit: policyForm.ttlUnit }, { onSaved: onClose, hidden: { shown: policyForm.shown } });
  return (
    <Dialog open onClose={onClose} title={t("sessions.policy.title")} description={t("sessions.policy.hint")}>
      <Form form={form} save={t("sessions.policy.save")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <div className="grid grid-cols-2 gap-3">
          <Field label={t("sessions.policy.value")} error={form.error("ttlValue")}>
            {(control) => <Input {...control} {...form.bind("ttlValue")} type="number" inputMode="numeric" min={1} max={maxMinutes} step={1} required />}
          </Field>
          <Field label={t("sessions.policy.unit")} error={form.error("ttlUnit")}>
            {(control) => <Select {...control} {...form.bind("ttlUnit")} options={["minutes", "hours", "days"].map((unit) => ({ value: unit, label: t(`sessions.unit.${unit}`) }))} />}
          </Field>
        </div>
        {policy.updatedAt && (
          <p className="text-sm text-muted">
            {t("sessions.policy.updatedBy", names.session(policy.updatedBy, policy.updatedAt))} · <Time at={policy.updatedAt} full />
          </p>
        )}
      </Form>
    </Dialog>
  );
}

export default function SessionsPage() {
  const { Page, Records } = useKit();
  const props = useProps<Props>();
  const { activeSessions } = props;
  const confirm = useConfirm();
  const [policyOpen, setPolicyOpen] = useState(false);
  // the one in use first, then by the latest activity
  const ordered = activeSessions.toSorted((a, b) => Number(b.current) - Number(a.current) || Date.parse(b.lastSeenAt) - Date.parse(a.lastSeenAt));
  const methods = [...new Set(activeSessions.map((session) => session.signInMethod))];
  const { rows, bar } = useNarrowed(ordered, {
    size: SESSION_ROWS,
    find: t("sessions.active.find"),
    text: (session) => `${device(session.clientFamily)} ${session.shortId}`,
    choice: { label: t("sessions.active.method"), of: (session) => session.signInMethod, options: methods.map((method) => ({ value: method, label: label("signInMethod", method) })) },
  });
  const { shown, more } = useFew(rows, SESSION_ROWS);
  const client = (session: ActiveSession) => (
    // neither is cut: in a narrow column the name wraps and the badge goes under it
    <span className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 whitespace-normal">
      <span className="min-w-0 break-words">{device(session.clientFamily)}</span>
      {session.current && <span className="shrink-0"><Badge tone="info">{t("sessions.active.currentBadge")}</Badge></span>}
    </span>
  );
  // ending the session in use signs the person out, and the menu and the question say so
  const revoke = (session: ActiveSession) => [
    {
      label: session.current ? t("nav.logout") : t("confirm.sessionRevoke.actionNamed", device(session.clientFamily)),
      danger: true,
      onSelect: () =>
        confirm.ask({
          title: t("confirm.sessionRevoke.title"),
          body: t(session.current ? "confirm.sessionRevoke.selfBody" : "confirm.sessionRevoke.body", device(session.clientFamily)),
          submit: session.current ? t("nav.logout") : t("confirm.sessionRevoke.submit"),
          action: "/sessions/revoke",
          fields: { familyId: session.familyId },
        }),
    },
  ];
  return (
    <Page
      title={t("nav.sessions")}
      description={t("sessions.policy.current", props.ttlDisplayValue, t(props.ttlDisplayUnitKey))}
      actions={[
        { label: t("sessions.policy.change"), onSelect: () => setPolicyOpen(true) },
        {
          label: t("sessions.active.revokeAll"),
          danger: true,
          onSelect: () =>
            confirm.ask({
              title: t("confirm.sessionsRevokeAll.title"),
              body: t("confirm.sessionsRevokeAll.body"),
              submit: t("confirm.sessionsRevokeAll.submit"),
              action: "/sessions/revoke-all",
            }),
        },
      ]}
    >
      {props.formErrorDetail && !policyOpen && (
        <Notice tone="bad" alert>
          {props.formErrorDetail}
        </Notice>
      )}
      {/* a list with pages has its count below it */}
      <Section title={t("sessions.active.title")} count={activeSessions.length > SESSION_ROWS + 2 ? undefined : activeSessions.length}>
        {bar}
        <Records
          name="sessions"
          paged
          label={t("sessions.active.title")}
          rows={shown}
          rowKey={(session) => session.familyId}
          columns={[
            { key: "client", header: t("sessions.active.client"), main: true, cell: client },
            // browsers of one kind are told apart by their id
            { key: "id", header: t("sessions.active.id"), cell: (session) => <Code>{session.shortId}</Code> },
            { key: "method", header: t("sessions.active.method"), cell: (session) => label("signInMethod", session.signInMethod) },
            { key: "seen", header: t("sessions.active.lastSeen"), essential: true, cell: (session) => <Time at={session.lastSeenAt} full /> },
            { key: "expires", header: t("sessions.active.expires"), desktopOnly: true, cell: (session) => <Time at={session.effectiveExpiresAt} full /> },
            { key: "created", header: t("sessions.active.created"), desktopOnly: true, largeOnly: true, cell: (session) => <Time at={session.createdAt} full /> },
          ]}
          item={(session) => ({
            title: client(session),
            status: label("signInMethod", session.signInMethod),
            facts: [
              <Code key="id">{session.shortId}</Code>,
              <span key="seen">
                {t("sessions.active.lastSeen")} <Time at={session.lastSeenAt} />
              </span>,
            ],
          })}
          actions={revoke}
          empty={<Empty title={t(activeSessions.length ? "common.noMatch" : "sessions.active.none")} />}
        />
        {more}
      </Section>
      {policyOpen && <PolicyDialog onClose={() => setPolicyOpen(false)} />}
      {confirm.dialog}
    </Page>
  );
}
