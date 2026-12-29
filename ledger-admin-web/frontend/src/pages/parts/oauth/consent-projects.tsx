// SPDX-License-Identifier: AGPL-3.0-or-later
// The permissions of each project: a line that tells what was chosen, and the choice itself in a popup.
import { ChevronRight } from "lucide-react";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import type { ProjectView } from "@/lib/types";
import { Button } from "@/ui/button";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import { type GrantPreset, type ProvidedPreset, sameScopes } from "../grants/model";
import { ScopePicker } from "../grants/scope-picker";

export interface ProjectChoiceProps {
  scopes: string[];
  providedPresets: ProvidedPreset[];
  presets: GrantPreset[];
}

export function ConsentProject({
  project,
  value,
  scopes,
  providedPresets,
  onOpen,
}: {
  project: ProjectView;
  /** The chosen permissions of this project. */
  value: string[];
  scopes: string[];
  providedPresets: ProvidedPreset[];
  onOpen: () => void;
}) {
  const preset = providedPresets.find((one) => sameScopes(one.scopes, value));
  return (
    <button type="button" aria-haspopup="dialog" onClick={onOpen} className="flex min-h-11 w-full items-center gap-2 py-1 text-left hover:bg-hover">
      <span className="flex min-w-0 flex-1 flex-wrap items-center gap-x-2">
        <span className="font-medium">{project.displayName}</span>
        <Code className="text-muted">{project.id}</Code>
      </span>
      {value.length > 0 && <span className="text-sm">{preset ? label("preset", preset.name) : t("grants.preset.custom", value.length)}</span>}
      <Badge tone="neutral">{t("oauth.consent.projectChosen", value.length, scopes.length)}</Badge>
      <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted" />
    </button>
  );
}

export function ConsentChoice({
  project,
  value,
  onChange,
  onSavePreset,
  scopes,
  providedPresets,
  presets,
}: ProjectChoiceProps & { project: ProjectView; value: string[]; onChange: (tokens: string[]) => void; onSavePreset: () => void }) {
  return (
    <fieldset aria-label={`${t("oauth.consent.projectScopesToggle")}: ${project.displayName}`}>
      <ScopePicker
        of={project.displayName}
        scopes={scopes}
        provided={providedPresets}
        presets={presets}
        value={value}
        onChange={onChange}
        field={{ name: "projectScopes", value: (token) => `${project.id}:${token}` }}
        extra={
          <Button aria-label={`${t("grants.presets.saveCurrent")}: ${project.displayName}`} onClick={onSavePreset}>
            {t("grants.presets.saveCurrent")}
          </Button>
        }
      />
    </fieldset>
  );
}
