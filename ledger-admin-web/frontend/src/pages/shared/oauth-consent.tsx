// SPDX-License-Identifier: AGPL-3.0-or-later
// The consent is sent by the browser itself: the answer leads to another site.
import { useState } from "react";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import type { ProjectView, Refusal } from "@/lib/types";
import { Field, Input } from "@/ui/field";
import { Badge, Notice } from "@/ui/status";
import { Entry, EntryCard } from "../entry";
import { ConsentProject, type ProjectChoiceProps } from "../parts/oauth/consent-projects";
import { ConsentDecision, PresetDialog } from "../parts/oauth/consent-actions";
import { RequestFacts, type RequestProps } from "../parts/oauth/request";

interface ConsentForm {
  clientId: string | null;
  redirectUri: string | null;
  responseType: string | null;
  state: string | null;
  codeChallenge: string | null;
  codeChallengeMethod: string | null;
  resource: string | null;
  scope: string | null;
  author: string;
  selectedProjectScopes: string[];
  note: string;
  consentId: string;
}

interface Props extends RequestProps, ProjectChoiceProps, Refusal {
  projects: ProjectView[];
  consentForm: ConsentForm;
  consentPreset?: { name: string | null; project: string | null } | null;
  flashKey?: string | null;
}

export default function OAuthConsentPage() {
  const props = useProps<Props>();
  const { csrf } = useApp();
  const { consentForm: kept, fieldErrors = {} } = props;
  const [author, setAuthor] = useState(kept.author);
  const [note, setNote] = useState(kept.note);
  const [chosen, setChosen] = useState(kept.selectedProjectScopes);
  const [presetFor, setPresetFor] = useState(props.consentPreset && props.formErrorDetail ? (props.consentPreset.project ?? "") : null);
  const of = (project: string) => chosen.filter((one) => one.startsWith(`${project}:`)).map((one) => one.slice(project.length + 1));
  const hidden: [string, string | null][] = [
    ["_csrf", csrf],
    ["clientId", kept.clientId],
    ["redirectUri", kept.redirectUri],
    ["responseType", kept.responseType],
    ["state", kept.state],
    ["codeChallenge", kept.codeChallenge],
    ["codeChallengeMethod", kept.codeChallengeMethod],
    ["resource", kept.resource],
    ["scope", kept.scope],
    ["consentId", kept.consentId],
    ["handoffMode", "page"],
  ];
  const fields = hidden.map(([name, value]) => <input key={name} type="hidden" name={name} value={value ?? ""} />);

  return (
    <EntryCard title={t("oauth.consent.title")} wide>
      <p className="text-muted">{t("oauth.consent.intro")}</p>
      {props.flashKey && <Notice tone="good">{t(props.flashKey)}</Notice>}
      {props.formErrorDetail && !props.consentPreset && (
        <Notice tone="bad" alert>
          {props.formErrorDetail}
        </Notice>
      )}
      <section aria-labelledby="oauth-client" className="space-y-3">
        <h2 id="oauth-client" className="flex flex-wrap items-center gap-2 text-md font-semibold">
          {props.client.clientName}
          <Badge>{label("oauthRegKind", props.client.registrationKind)}</Badge>
        </h2>
        <RequestFacts {...props} />
      </section>
      <section aria-labelledby="oauth-permissions" className="space-y-4">
        <h2 id="oauth-permissions" className="text-md font-semibold">
          {t("oauth.consent.projectsTitle")}
        </h2>
        <Notice tone="warn">{t("oauth.consent.verifyWarning")}</Notice>
        <form id="oauth-consent-form" method="post" action="/oauth/authorize/consent" className="space-y-4">
          {fields}
          <Field label={t("oauth.consent.authorLabel")} hint={t("oauth.consent.authorHint")} error={fieldErrors.author}>
            {(control) => <Input {...control} name="author" value={author} onChange={(event) => setAuthor(event.target.value)} spellCheck={false} required />}
          </Field>
          <Field label={t("oauth.consent.noteLabel")} hint={t("oauth.consent.noteHint")} error={fieldErrors.note}>
            {(control) => <Input {...control} name="note" value={note} onChange={(event) => setNote(event.target.value)} maxLength={500} />}
          </Field>
          {props.projects.length === 0 && <p className="text-muted">{t("oauth.consent.projectsNone")}</p>}
          <Notice>
            {t("oauth.consent.keepsGrants")}{" "}
            <a href="/grants" target="_blank" rel="noopener" className="inline-flex min-h-6 touch:min-h-11 items-center text-accent underline">
              {t("oauth.consent.revokeHere")}
            </a>
          </Notice>
          {props.projects.length > 0 && (
            <div role="group" aria-label={t("grants.scopes")} className="space-y-2">
              <p className="text-sm text-muted">{t("oauth.consent.projectsHint")}</p>
              {fieldErrors.projectScopes && <p className="text-sm text-bad">{fieldErrors.projectScopes}</p>}
              <div className="divide-y border-y">
                {props.projects.map((project) => (
                  <ConsentProject
                    key={project.id}
                    project={project}
                    scopes={props.scopes}
                    providedPresets={props.providedPresets}
                    presets={props.presets}
                    value={of(project.id)}
                    onChange={(tokens) => setChosen((before) => [...before.filter((one) => !one.startsWith(`${project.id}:`)), ...tokens.map((token) => `${project.id}:${token}`)])}
                    onSavePreset={() => setPresetFor(project.id)}
                  />
                ))}
              </div>
            </div>
          )}
          <ConsentDecision clientName={props.client.clientName} redirectHost={props.redirectHost} />
        </form>
      </section>
      {presetFor !== null && (
        <PresetDialog
          project={presetFor}
          onClose={() => setPresetFor(null)}
          fields={
            <>
              {fields}
              <input type="hidden" name="author" value={author} />
              <input type="hidden" name="note" value={note} />
              {chosen.map((one) => (
                <input key={one} type="hidden" name="projectScopes" value={one} />
              ))}
            </>
          }
          name={props.consentPreset?.name ?? ""}
          refusal={props.consentPreset ? props.formErrorDetail : null}
          nameError={fieldErrors.presetName}
        />
      )}
    </EntryCard>
  );
}

OAuthConsentPage.layout = Entry;
