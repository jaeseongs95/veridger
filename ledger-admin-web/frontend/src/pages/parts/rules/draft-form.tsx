// SPDX-License-Identifier: AGPL-3.0-or-later
// The forms that add, change and retire a rule. Each takes effect at once or waits in the drafts.
import { useId, useRef } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Choice, Field, FieldGroup, Input, Select, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Disclosure } from "@/ui/layout";
import { ReauthBefore, ReauthToken } from "./reauth";
import { type Rule, type SentDraft, type Space, type WorkProps } from "./types";

/** Saving is the first button and applies at once; the second gathers the rule in the drafts. */
function useSaveForm<T extends Record<string, string | string[]>>(space: Space, initial: T, hidden: Record<string, string | number | null>, onSaved: () => void) {
  const collect = useRef(false);
  const form = usePageForm(`${space.path}/drafts`, initial, {
    onSaved,
    hidden,
    send: (data) => (collect.current ? { ...data, collect: true } : data),
  });
  const gather = () => {
    collect.current = true;
    form.submit();
    collect.current = false;
  };
  return { form, gather };
}

const Gather = ({ text, run, busy }: { text: string; run: () => void; busy: boolean }) => (
  <Button onClick={run} disabled={busy}>
    {text}
  </Button>
);

/** A new rule, or with `rule` a change of one; `sent` is the form that was refused. */
export function RuleEditor({ space, rules, rule, sent, onSaved }: { space: Space; rules: Rule[]; rule?: Rule; sent?: SentDraft; onSaved: () => void }) {
  const props = useProps<WorkProps>();
  const from = sent ?? rule;
  const { form, gather } = useSaveForm(
    space,
    {
      title: from?.title ?? "",
      level: from?.level ?? "MUST",
      role: from?.role ?? "ALL",
      kindCode: from?.kindCode ?? props.kinds[0]?.code ?? "",
      sortOrder: from ? String(from.sortOrder ?? "") : "10",
      phases: from ? (from.phases ?? []) : ["GENERAL"],
      body: from?.body ?? "",
      adrRef: from?.adrRef ?? "",
      overridesRuleId: from?.overridesRuleId ?? "",
      sourceQuote: from?.sourceQuote ?? "",
      reason: sent?.reason ?? "",
      reauthToken: "",
    },
    {
      action: rule ? "CHANGE" : "ADD",
      operationKey: (rule ? props.changeDraftKeys[rule.ruleId] : props.addDraftKey) ?? null,
      expectedDraftRev: props.draftRev,
      ...(rule ? { ruleId: rule.ruleId } : {}),
    },
    onSaved,
  );
  const phases = form.data.phases;
  const others = useId();
  // what is filled in or refused is not left folded away
  const extraShown = !!(from?.adrRef || from?.overridesRuleId || from?.sourceQuote) || ["adrRef", "overridesRuleId", "sourceQuote", "sortOrder"].some((name) => !!form.error(name));
  return (
    <div className="space-y-5">
      <ReauthBefore required={space.global} />
      <Form form={form} save={t("rules.draft.apply")} extra={<Gather text={t(rule ? "rules.draft.stageEdit" : "rules.draft.save")} run={gather} busy={form.busy} />}>
        <Field label={t("col.title")} error={form.error("title")}>
          {(control) => <Input {...control} {...form.bind("title")} required maxLength={200} />}
        </Field>
        <div className="grid gap-5 sm:grid-cols-2">
          <Field label={t("rules.field.level")} error={form.error("level")}>
            {(control) => <Select {...control} {...form.bind("level")} options={props.levels.map((value) => ({ value, label: label("ruleLevel", value) }))} />}
          </Field>
          <Field label={t("rules.field.role")} error={form.error("role")}>
            {(control) => <Select {...control} {...form.bind("role")} options={props.roles.map((value) => ({ value, label: label("ruleRole", value) }))} />}
          </Field>
          <Field label={t("rules.field.kind")} error={form.error("kindCode")}>
            {(control) => <Select {...control} {...form.bind("kindCode")} options={props.kinds.map((kind) => ({ value: kind.code, label: localName(kind.nameKo, kind.nameEn, kind.code) }))} />}
          </Field>
        </div>
        <FieldGroup legend={t("rules.field.phases")}>
          <div className="flex flex-wrap gap-x-5">
            {props.phases.map((phase) => (
              <Choice
                key={phase}
                label={label("rulePhase", phase)}
                name="phases"
                value={phase}
                checked={phases.includes(phase)}
                onChange={(event) => form.set("phases", event.target.checked ? [...phases, phase] : phases.filter((one) => one !== phase))}
              />
            ))}
          </div>
          {form.error("phases") && <p className="text-sm text-bad">{form.error("phases")}</p>}
        </FieldGroup>
        <Field label={t("rules.field.body")} error={form.error("body")}>
          {(control) => <Textarea {...control} {...form.bind("body")} required rows={6} maxLength={4000} />}
        </Field>
        <Disclosure plain title={t("rules.draft.more")} open={extraShown}>
          <div className="grid gap-5 sm:grid-cols-2">
            <Field label={t("rules.field.adrRef")} error={form.error("adrRef")} optional>
              {(control) => <Input {...control} {...form.bind("adrRef")} spellCheck={false} maxLength={64} />}
            </Field>
            <Field label={t("rules.field.overrides")} hint={t("rules.field.overridesHint")} error={form.error("overridesRuleId")} optional>
              {(control) => <Input {...control} {...form.bind("overridesRuleId")} list={others} spellCheck={false} maxLength={64} />}
            </Field>
            {/* a rule of the same set cannot be overridden */}
            <datalist id={others}>
              {rules
                .filter((one) => one.setCode !== space.ownSet)
                .map((one) => (
                  <option key={one.ruleId} value={one.ruleId}>
                    {one.title}
                  </option>
                ))}
            </datalist>
            <Field label={t("rules.field.sourceQuote")} error={form.error("sourceQuote")} optional>
              {(control) => <Input {...control} {...form.bind("sourceQuote")} maxLength={props.limits.ruleSourceQuote} />}
            </Field>
            <Field label={t("rules.field.sortOrder")} hint={t("rules.field.sortOrderHint")} error={form.error("sortOrder")} optional>
              {(control) => <Input {...control} {...form.bind("sortOrder")} type="number" inputMode="numeric" min={0} max={999999} />}
            </Field>
          </div>
        </Disclosure>
        <Field label={t("rules.draft.reason")} hint={t("rules.draft.reasonHint")} error={form.error("ruleReason")} optional>
          {(control) => <Input {...control} {...form.bind("reason")} minLength={10} maxLength={1000} />}
        </Field>
        <ReauthToken required={space.global} bind={form.bind("reauthToken")} error={form.error("reauthToken")} />
      </Form>
    </div>
  );
}

export function RetireRule({ space, rule, sent, onSaved }: { space: Space; rule: Rule; sent?: SentDraft; onSaved: () => void }) {
  const props = useProps<WorkProps>();
  const { form, gather } = useSaveForm(
    space,
    { reason: sent?.reason ?? "", reauthToken: "" },
    { action: "RETIRE", operationKey: props.retireDraftKeys[rule.ruleId] ?? null, expectedDraftRev: props.draftRev, ruleId: rule.ruleId },
    onSaved,
  );
  return (
    <div className="space-y-5">
      <p className="font-semibold">{rule.title}</p>
      <ReauthBefore required={space.global} />
      <Form form={form} save={t("rules.draft.applyRetire")} look="danger" extra={<Gather text={t("rules.draft.stageRetire")} run={gather} busy={form.busy} />}>
        <Field label={t("rules.draft.reason")} hint={t("rules.draft.reasonHint")} error={form.error("ruleReason")} optional>
          {(control) => <Input {...control} {...form.bind("reason")} minLength={10} maxLength={1000} />}
        </Field>
        <ReauthToken required={space.global} bind={form.bind("reauthToken")} error={form.error("reauthToken")} />
      </Form>
    </div>
  );
}
