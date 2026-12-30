// SPDX-License-Identifier: AGPL-3.0-or-later
// The two forms that decide a proposal: approving it, into effect or into the drafts, and rejecting it.
import { useRef } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Field, Textarea } from "@/ui/field";
import { Form, LeaveButton, usePageForm } from "@/ui/form";
import { TextLink } from "@/ui/text";
import { ReauthBefore, ReauthToken } from "./reauth";
import { type Proposal, type Space, tabHref, type WorkProps } from "./types";

export const rejects = (decision: string | null | undefined) => decision?.trim().toUpperCase() === "REJECT";

/** The way to the draft that stands against the decision. */
export function DraftsLink({ space }: { space: Space }) {
  const { formErrorCode } = useProps();
  if (formErrorCode !== "DRAFT_EXISTS") return null;
  return <TextLink href={tabHref(space, "publish")}>{t("rules.proposal.showDrafts")}</TextLink>;
}

interface Decision {
  space: Space;
  proposal: Proposal;
  onSaved: () => void;
}

const hiddenOf = (proposal: Proposal, draftRev: number) => ({ expectedVersion: proposal.version, expectedDraftRev: draftRev });

export function Approve({ space, proposal, onSaved }: Decision) {
  const { draftRev, refusedDecision } = useProps<WorkProps>();
  const sent = refusedDecision?.proposalId === proposal.proposalId && !rejects(refusedDecision.decision) ? refusedDecision.reason : null;
  const decision = useRef("APPLY");
  const form = usePageForm(
    `${space.path}/proposals/${encodeURIComponent(proposal.proposalId)}/decide`,
    { reason: sent ?? proposal.reason, reauthToken: "" },
    { onSaved, hidden: hiddenOf(proposal, draftRev), send: (data) => ({ ...data, decision: decision.current }) },
  );
  const accept = () => {
    decision.current = "ACCEPT";
    form.submit();
    decision.current = "APPLY";
  };
  return (
    <div className="space-y-5">
      <ReauthBefore required={space.global} />
      <Form
        form={form}
        save={t("rules.proposal.apply")}
        extra={
          <>
            <LeaveButton />
            <Button onClick={accept} disabled={form.busy}>
              {t("rules.proposal.accept")}
            </Button>
          </>
        }
      >
        {form.refusal && <DraftsLink space={space} />}
        <Field label={t("rules.proposal.acceptReason")} hint={t("rules.proposal.acceptReasonHint")} error={form.error("decisionReason")}>
          {(control) => <Textarea {...control} {...form.bind("reason")} rows={3} minLength={10} maxLength={1000} />}
        </Field>
        <ReauthToken required={space.global} bind={form.bind("reauthToken")} error={form.error("reauthToken")} />
      </Form>
    </div>
  );
}

export function Reject({ space, proposal, onSaved }: Decision) {
  const { draftRev, refusedDecision } = useProps<WorkProps>();
  const sent = refusedDecision?.proposalId === proposal.proposalId && rejects(refusedDecision.decision) ? refusedDecision.reason : null;
  const form = usePageForm(
    `${space.path}/proposals/${encodeURIComponent(proposal.proposalId)}/decide`,
    { reason: sent ?? "" },
    { onSaved, hidden: { decision: "REJECT", ...hiddenOf(proposal, draftRev) } },
  );
  return (
    <Form form={form} save={t("rules.proposal.reject")} look="danger">
      {form.refusal && <DraftsLink space={space} />}
      <Field label={t("rules.proposal.rejectReason")} error={form.error("decisionReason")}>
        {(control) => <Textarea {...control} {...form.bind("reason")} required rows={3} minLength={10} maxLength={1000} />}
      </Field>
    </Form>
  );
}
