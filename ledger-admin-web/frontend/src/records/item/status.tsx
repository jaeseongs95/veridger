// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, stateLabel } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { Dialog } from "@/ui/dialog";
import { Field, Select, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { Action } from "@/ui/menu";
import { Notice, Status } from "@/ui/status";
import { TextLink } from "@/ui/text";
import type { ItemPage } from "./types";

const REFUSED: Record<string, string> = {
  VERIFICATION_REQUIRED: "status.refused.title",
  TESTS_INCOMPLETE: "status.tests.refused.title",
  CASES_NOT_RETURNED: "status.tests.refused.title",
  RULES_UNCHECKED: "status.rules.refused.title",
};

function path({ entity, id }: ItemPage["statusChoices"]): string {
  const page = recordHref(entity, id) ?? "";
  return page.includes("?") ? page.replace("/detail?", "/status?") : `${page}/status`;
}

function StatusForm({ onSaved }: { onSaved: () => void }) {
  const page = useProps<ItemPage & Refusal>();
  const { statusChoices: choices, verification, testsCard: tests, ruleCheckWarning: rules } = page;
  const form = usePageForm(
    path(choices),
    { to: "", reason: "", verificationWaivedReason: "", testsWaivedReason: "", rulesWaivedReason: "" },
    { onSaved, hidden: { version: choices.version, operationKey: page.statusOperationKey } },
  );
  const { to } = form.data;
  const completing = to !== "" && to === choices.completion;
  const unverified = completing && choices.verificationGap !== null;
  const untested = completing && choices.testsBlocked;
  const unchecked = rules && to !== "" && to === page.ruleCheckCompletion ? rules : null;
  // what a completion asks for is said here, not on the page
  const free = completing && !unverified && verification ? (!verification.enforced ? "verificationCard.spec" : !verification.required ? "verificationCard.notRequired" : null) : null;
  const title = form.refusal && REFUSED[page.formErrorCode ?? ""];
  const save = unverified && form.data.verificationWaivedReason
    ? "status.waiver.submit"
    : untested && form.data.testsWaivedReason
      ? "status.tests.waiver.submit"
      : unchecked && form.data.rulesWaivedReason
        ? "status.rules.waiver.submit"
        : "status.submit";
  return (
    <Form form={title ? { ...form, refusal: t(title) } : form} save={t(save)} blocked={!to}>
      <Field label={t("status.to")} hint={t("status.required")} error={form.error("to")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("to")}
            required
            options={[
              { value: "", label: t("status.select") },
              ...choices.targets.map((target) => ({
                value: target,
                label: target === choices.reopen ? t("status.reopenAs", stateLabel(choices.entity, target)) : stateLabel(choices.entity, target),
              })),
            ]}
          />
        )}
      </Field>
      <Field label={t("status.reason")} hint={`${t("status.hint")} ${t("status.count", form.data.reason.length)}`} error={form.error("reason")}>
        {(control) => <Textarea {...control} {...form.bind("reason")} required minLength={10} maxLength={1000} />}
      </Field>
      {free && <p className="text-sm text-muted">{t(free)}</p>}
      {completing && tests?.supported && !tests.gateEnabled && <p className="text-sm text-muted">{t("testsCard.gateOff")}</p>}
      {unverified && (
        <>
          <Notice tone="warn" live>
            {label("statusVerification", choices.verificationGap)}
            {verification?.latest && (
              <p>
                <TextLink href={`/verifications/${verification.latest.id}`}>{t("status.refused.view")}</TextLink>
              </p>
            )}
          </Notice>
          <Field label={t("status.waiver")} hint={t("status.waiver.hint")} error={form.error("verificationWaivedReason")} optional>
            {(control) => <Textarea {...control} {...form.bind("verificationWaivedReason")} maxLength={2000} />}
          </Field>
        </>
      )}
      {untested && (
        <>
          <Notice tone="warn" live>
            {tests?.blocks && (
              <p>
                {tests.owes
                  ? t("status.tests.askedBack")
                  : choices.testsMembers === 0
                    ? t("status.tests.emptyScope")
                    : t("status.tests.unmet", choices.testsUnmet, choices.testsMembers)}
              </p>
            )}
            {page.completionHolds.map((hold) => (
              <p key={hold.held}>{t(hold.held === "ITEMS" ? "status.tests.itemsNotReturned" : "status.tests.uncovered", hold.names)}</p>
            ))}
          </Notice>
          <Field label={t("status.tests.waiver")} hint={t("status.tests.waiver.hint")} error={form.error("testsWaivedReason")} optional>
            {(control) => <Textarea {...control} {...form.bind("testsWaivedReason")} maxLength={2000} />}
          </Field>
        </>
      )}
      {unchecked && (
        <>
          <Notice tone="warn" title={t("status.rulesUncheckedNoteTitle", unchecked.missing.length)}>
            <ul>
              {unchecked.missing.map((rule) => (
                <li key={rule.ruleId}>
                  {rule.ruleId} v{rule.verNo} {rule.title}
                </li>
              ))}
            </ul>
          </Notice>
          <Field label={t("status.rules.waiver")} hint={t("status.rules.waiver.hint")} error={form.error("rulesWaivedReason")} optional>
            {(control) => <Textarea {...control} {...form.bind("rulesWaivedReason")} maxLength={1000} />}
          </Field>
        </>
      )}
    </Form>
  );
}

/** The change of the state: the action that opens it, and its dialog for the page to place. */
export function useStatusChange(): { action: Action | undefined; dialog: ReactNode } {
  const { statusChoices: choices } = useProps<ItemPage>();
  const [open, setOpen] = useState(false);
  if (choices.targets.length === 0) return { action: undefined, dialog: null };
  return {
    action: { label: t("status.openSheet"), onSelect: () => setOpen(true) },
    dialog: (
      <Dialog
        open={open}
        onClose={() => setOpen(false)}
        title={t("status.title")}
        description={
          <>
            {t("status.current")}: <Status state={choices.state}>{stateLabel(choices.entity, choices.state)}</Status>
            {choices.reopen && <span className="mt-1 block">{t("status.verified", stateLabel(choices.entity, choices.reopen))}</span>}
          </>
        }
      >
        <StatusForm onSaved={() => setOpen(false)} />
      </Dialog>
    ),
  };
}
