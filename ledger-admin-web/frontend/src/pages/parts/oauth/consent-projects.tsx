// SPDX-License-Identifier: AGPL-3.0-or-later
// The permissions of each project, one closed group for each unless it holds a choice.
import { useState } from "react";
import { t } from "@/lib/i18n";
import type { ProjectView } from "@/lib/types";
import { Button } from "@/ui/button";
import { Disclosure } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";
import type { GrantPreset, ProvidedPreset } from "../grants/model";
import { ScopePicker } from "../grants/scope-picker";

export interface ProjectChoiceProps {
  scopes: string[];
  providedPresets: ProvidedPreset[];
  presets: GrantPreset[];
}

interface Props extends ProjectChoiceProps {
  project: ProjectView;
  /** The chosen permissions of this project. */
  value: string[];
  onChange: (tokens: string[]) => void;
  onSavePreset: () => void;
}

export function ConsentProject({ project, value, onChange, onSavePreset, scopes, providedPresets, presets }: Props) {
  const [open] = useState(value.length > 0);
  return (
    <Disclosure
      plain
      open={open}
      title={
        <span className="flex flex-wrap items-center gap-2">
          {project.displayName}
          <Code className="text-muted">{project.id}</Code>
          <Badge tone="neutral">{t("oauth.consent.projectChosen", value.length, scopes.length)}</Badge>
        </span>
      }
    >
      <fieldset aria-label={`${t("oauth.consent.projectScopesToggle")}: ${project.displayName}`}>
        <ScopePicker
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
    </Disclosure>
  );
}
