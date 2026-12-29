// SPDX-License-Identifier: AGPL-3.0-or-later
// The choice of permissions, shared by the grant forms, the presets and the consent of an OAuth client.
import { CircleHelp } from "lucide-react";
import { type ReactNode, useState } from "react";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Button } from "@/ui/button";
import { Choice, Input } from "@/ui/field";
import { Disclosure } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Notice } from "@/ui/status";
import { type GrantPreset, groupOf, type ProvidedPreset, sameScopes, SENSITIVE } from "./model";

export interface ScopePickerProps {
  /** All permissions, as the server lists them. */
  scopes: string[];
  value: string[];
  onChange: (tokens: string[]) => void;
  provided: ProvidedPreset[];
  presets: GrantPreset[];
  /** Called when a saved preset is applied, so that a form can take its default expiry. */
  onPreset?: (preset: GrantPreset) => void;
  /** Whether the form has an expiry that a saved preset can fill. */
  expiry?: boolean;
  /** The stored permissions; what differs from them is marked. */
  initial?: string[];
  /** The field and its value when the browser itself sends the form. */
  field?: { name: string; value: (token: string) => string };
  /** What the buttons add, such as saving the choice. */
  extra?: ReactNode;
  /** Whose permissions they are, where the page has several of these choices. */
  of?: string;
}

function grouped(tokens: string[]): { group: string | null; members: string[] }[] {
  const found = new Map<string, string[]>();
  for (const token of tokens) found.set(groupOf(token) ?? token, [...(found.get(groupOf(token) ?? token) ?? []), token]);
  return [...found.values()].map((members) => ({ group: groupOf(members[0]!), members }));
}

export function ScopePicker({ scopes: tokens, value, onChange, provided, presets, onPreset, expiry, initial, field, extra, of }: ScopePickerProps) {
  const named = (action: string) => (of ? `${action}: ${of}` : undefined);
  const [applied, setApplied] = useState<string | null>(null);
  const [search, setSearch] = useState("");
  const query = search.trim().toLowerCase();
  const saved = useFew(presets.filter((preset) => preset.name.toLowerCase().includes(query)), 6);
  // one help text at a time: opened one after another they stacked up over the permissions
  const [helped, setHelped] = useState<string | null>(null);
  const choose = (chosen: string[]) => onChange(tokens.filter((token) => chosen.includes(token)));
  const toggle = (members: string[], on: boolean) => {
    setApplied(null);
    choose(on ? [...value, ...members] : value.filter((token) => !members.includes(token)));
  };
  const same = provided.find((preset) => sameScopes(preset.scopes, value));
  const current = same ? label("preset", same.name) : value.length === 0 ? t("grants.preset.nothing") : t("grants.preset.custom", value.length);

  return (
    <div className="min-w-0 space-y-4">
      <p className="text-xs text-muted">{t("grants.preset.help")}</p>
      <div role="group" aria-label={t("grants.preset.provided")} className="grid grid-cols-3 gap-2">
        {provided.map((preset) => (
          <button
            key={preset.name}
            type="button"
            aria-pressed={preset === same}
            onClick={() => {
              setApplied(null);
              choose(preset.scopes);
            }}
            className="min-h-11 rounded-md border px-3 py-2 text-left hover:bg-hover aria-pressed:border-accent aria-pressed:bg-accent-soft"
          >
            <span className="block font-medium">{label("preset", preset.name)}</span>
            {/* on a phone the three stand in one row, by name */}
            <span className="block text-xs text-muted max-sm:sr-only">{label("presetDesc", preset.name)}</span>
          </button>
        ))}
      </div>
      {presets.length > 0 && (
        // closed at the start: the permissions are what is chosen here, and many saved presets pushed them screens down
        <Disclosure plain title={t("grants.presets.saved", presets.length)}>
        {presets.length > 8 && (
          <Input
            aria-label={t("ui.findByName")}
            placeholder={t("ui.findByName")}
            value={search}
            className="mb-2"
            onChange={(event) => setSearch(event.target.value)}
            // Enter in this box must not send the form around it
            onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
          />
        )}
        <div role="group" aria-label={t("grants.presets.customLabel")} className="flex min-w-0 flex-wrap items-center gap-2">
          {saved.shown.map((preset) => (
            <Button
              key={preset.id}
              title={preset.description ? `${preset.name} — ${preset.description}` : preset.name}
              // a long name ends with an ellipsis: unbroken, it made the popup wider than the screen
              className="max-w-full min-w-0 shrink"
              onClick={() => {
                choose(preset.scopes);
                onPreset?.(preset);
                setApplied(preset.name);
              }}
            >
              <span className="min-w-0 truncate">{preset.name}</span>
              {expiry && preset.defaultExpiryDays !== null && <span className="text-muted">({t("grants.presets.expiryShort", preset.defaultExpiryDays)})</span>}
              {preset.hasSensitiveScopes && <Badge tone="warn">{t("grants.scope.sensitive")}</Badge>}
            </Button>
          ))}
          {saved.more}
        </div>
        </Disclosure>
      )}
      <p role="status">
        {t("grants.preset.current")} <strong>{current}</strong>
        {applied && <span className="ml-2 text-sm text-muted">{t("grants.presets.applied", applied)}</span>}
      </p>
      <div className="flex flex-wrap gap-2">
        <Button look="ghost" aria-label={named(t("grants.preset.all"))} onClick={() => toggle(tokens, true)}>
          {t("grants.preset.all")}
        </Button>
        <Button look="ghost" aria-label={named(t("grants.preset.none"))} onClick={() => toggle(tokens, false)}>
          {t("grants.preset.none")}
        </Button>
        {initial && !sameScopes(initial, value) && (
          <Button look="ghost" onClick={() => choose(initial)}>
            {t("grants.matrix.reset")}
          </Button>
        )}
        {extra}
      </div>
      {/* side by side where there is room: one under another, the permissions were several screens long */}
      <div className="@container">
        <div className="grid border-t @xl:grid-cols-2 @xl:gap-x-4">
          {grouped(tokens).map(({ group, members }) => (
            <fieldset key={members[0]} className="min-w-0 border-b px-3 py-2">
              <legend className="sr-only">{group ? label("grantGroup", group) : label("scope", members[0])}</legend>
              {group && (
                <Choice
                  label={<span className="font-semibold">{label("grantGroup", group)}</span>}
                  checked={members.every((token) => value.includes(token))}
                  ref={(box) => {
                    if (box) box.indeterminate = members.some((token) => value.includes(token)) && !members.every((token) => value.includes(token));
                  }}
                  onChange={(event) => toggle(members, event.target.checked)}
                />
              )}
              <div className={group ? "pl-6" : undefined}>
                {members.map((token) => (
                  <ScopeRow
                    key={token}
                    token={token}
                    checked={value.includes(token)}
                    change={initial && initial.includes(token) !== value.includes(token) ? (value.includes(token) ? "adding" : "removing") : null}
                    onChange={(on) => toggle([token], on)}
                    field={field}
                    help={helped === token}
                    onHelp={() => setHelped(helped === token ? null : token)}
                  />
                ))}
              </div>
            </fieldset>
          ))}
        </div>
      </div>
      {value.includes("rule_publish") && (
        <Notice tone="warn" alert title={t("grants.warning.rulePublish.title")}>
          {t("grants.warning.rulePublish.body")}
        </Notice>
      )}
      {value.includes("rule_propose") && (
        <Notice tone="warn" alert title={t("grants.warning.rulePropose.title")}>
          {t("grants.warning.rulePropose.body")}
        </Notice>
      )}
    </div>
  );
}

interface RowProps {
  token: string;
  checked: boolean;
  change: "adding" | "removing" | null;
  onChange: (on: boolean) => void;
  field: ScopePickerProps["field"];
  help: boolean;
  onHelp: () => void;
}

function ScopeRow({ token, checked, change, onChange, field, help, onHelp }: RowProps) {
  return (
    <div>
      <div className="flex items-start gap-2">
        <Choice
          className="min-w-0 flex-1"
          name={field?.name ?? "scopes"}
          value={field ? field.value(token) : token}
          checked={checked}
          onChange={(event) => onChange(event.target.checked)}
          label={
            <span className="flex flex-wrap items-center gap-2">
              {label("scope", token)}
              {SENSITIVE.has(token) && <Badge tone="warn">{t("grants.scope.sensitive")}</Badge>}
              {change && <Badge tone={change === "adding" ? "good" : "bad"}>{t(`grants.matrix.${change}`)}</Badge>}
            </span>
          }
          // the help says what the short line says and more, so it takes its place
          hint={help ? undefined : label("scopeDesc", token)}
        />
        <Button look="ghost" label={t("grants.scope.helpLabel", label("scope", token))} icon={<CircleHelp />} aria-expanded={help} onClick={onHelp} />
      </div>
      {help && <p className="pb-2 pl-6 text-sm text-muted">{label("scopeHelp", token)}</p>}
    </div>
  );
}
