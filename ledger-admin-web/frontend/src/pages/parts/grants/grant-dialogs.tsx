// SPDX-License-Identifier: AGPL-3.0-or-later
// The two forms that change permissions. Both can save the choice as a preset without losing what was typed.
import { type ReactNode, useContext, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Dialog } from "@/ui/dialog";
import { FooterPlace } from "@/ui/dialog-footer";
import { useLeaveDialog } from "@/ui/dialog-state";
import { Field, FieldGroup, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import { Parts } from "@/ui/parts";
import { ExpiryField } from "./expiry";
import { daysFromNow, type GrantPreset, type GrantsProps, hostName, type ProjectGrant } from "./model";
import { PresetForm } from "./preset-form";
import { ScopePicker } from "./scope-picker";

/** The form that waits behind the one of the preset: hidden, and its actions with it instead of at the foot of the dialog. */
function SetAside({ away, children }: { away: boolean; children: ReactNode }) {
  const place = useContext(FooterPlace);
  return (
    <FooterPlace value={away ? false : place}>
      <div hidden={away}>{children}</div>
    </FooterPlace>
  );
}

function WithPreset({
  title,
  description,
  onClose,
  saving,
  stop,
  children,
}: {
  title: string;
  description: string;
  onClose: () => void;
  saving: string[] | null;
  stop: () => void;
  children: ReactNode;
}) {
  return (
    <Dialog
      open
      onClose={onClose}
      // a low screen, such as a zoomed one, has no room for a description above the fields
      title={saving ? t("grants.presets.editor.addTitle") : title}
      description={saving ? undefined : <span className="[@media(max-height:500px)]:hidden">{description}</span>}
      wide
    >
      {saving && <PresetForm chosen={saving} onDone={stop} onCancel={stop} />}
      <SetAside away={saving !== null}>{children}</SetAside>
    </Dialog>
  );
}

/** A saved preset with a default expiry fills the expiry of the form. */
const fillExpiry = (set: (expiresAt: string) => void) => (preset: GrantPreset) => {
  if (preset.defaultExpiryDays) set(daysFromNow(preset.defaultExpiryDays));
};

/**
 * The name of a tab of a grant form, which tells that a field in it was refused: the other tab may be the open one.
 */
const tabTitle = (name: string, errors: (string | undefined)[]) => (errors.some(Boolean) ? `${name} · ${t("grants.tab.error")}` : name);

function RevokeInstead({ onRevoke }: { onRevoke: () => void }) {
  const leave = useLeaveDialog();
  return (
    // a second look, not the colour of danger: the question that follows has it, and here it outshone saving
    <Button look="ghost" className="w-fit text-bad" onClick={() => leave(onRevoke)}>
      {t("grants.project.revokeAllAction")}
    </Button>
  );
}

export function EditGrant({
  author,
  grant,
  onClose,
  onRevoke,
}: {
  author: string;
  grant: ProjectGrant;
  onClose: () => void;
  onRevoke: () => void;
}) {
  const props = useProps<GrantsProps>();
  const names = useNames();
  const [saving, setSaving] = useState<string[] | null>(null);
  // the grants the form was filled from stay the same when the page is shown again after a refusal
  const [shownGrants] = useState(grant.grantIds);
  const [initial] = useState({ scopes: grant.scopes, expiresAt: grant.expiresAtIso, note: grant.note ?? "" });
  const form = usePageForm("/grants/sync", initial, {
    onSaved: onClose,
    hidden: { author, project: grant.project, shownGrants, returnTo: props.returnTo },
  });
  const added = form.data.scopes.filter((token) => !initial.scopes.includes(token)).length;
  const removed = initial.scopes.filter((token) => !form.data.scopes.includes(token)).length;
  const terms = form.data.expiresAt.trim() !== initial.expiresAt || form.data.note.trim() !== initial.note;
  const changes = [
    added > 0 && t("grants.matrix.added", added),
    removed > 0 && t("grants.matrix.removed", removed),
    terms && t("grants.matrix.terms"),
  ].filter(Boolean);
  return (
    <WithPreset
      title={t("grants.modal.editScopesTitle")}
      description={t("grants.modal.editScopesHelp")}
      onClose={onClose}
      saving={saving}
      stop={() => setSaving(null)}
    >
      <Form form={form} className="max-w-none" save={t("grants.matrix.save")} look={changes.length ? "primary" : "secondary"}>
        <Parts
          inside
          parts={[
            {
              key: "session",
              title: tabTitle(t("grants.tab.session"), [form.error("syncExpiresAt"), form.error("syncNote")]),
              keep: true,
              content: (
                <>
                  <Facts
                    items={[
                      [t("grants.author"), names.session(author)],
                      [t("common.project"), props.projectNames[grant.project] ?? grant.project],
                    ]}
                  />
                  <ExpiryField
                    value={form.data.expiresAt}
                    onChange={(value) => form.set("expiresAt", value)}
                    error={form.error("syncExpiresAt")}
                  />
                  <Field label={t("grants.note")} error={form.error("syncNote")}>
                    {(control) => <Input {...control} {...form.bind("note")} maxLength={500} />}
                  </Field>
                  <RevokeInstead onRevoke={onRevoke} />
                </>
              ),
            },
            {
              key: "scopes",
              title: tabTitle(t("grants.scopes"), [form.error("syncScopes")]),
              keep: true,
              content: (
                <FieldGroup
                  className="grid-cols-[minmax(0,1fr)] [&>legend]:sr-only"
                  legend={t("grants.scopes")}
                  error={form.error("syncScopes")}
                >
                  <ScopePicker
                    scopes={props.scopes}
                    provided={props.providedPresets}
                    presets={props.presets}
                    value={form.data.scopes}
                    onChange={(scopes) => form.set("scopes", scopes)}
                    initial={initial.scopes}
                    expiry
                    onPreset={fillExpiry((value) => form.set("expiresAt", value))}
                    extra={<Button onClick={() => setSaving(form.data.scopes)}>{t("grants.presets.saveCurrent")}</Button>}
                  />
                </FieldGroup>
              ),
            },
          ]}
        />
        <output className={cx("block", changes.length ? "font-medium" : "text-muted")}>
          {changes.length ? t("grants.matrix.changed", changes.join(" · ")) : t("grants.matrix.unchanged")}
        </output>
      </Form>
    </WithPreset>
  );
}

export interface AddTo {
  author: string;
  alias: string | null;
  shownAlias: string;
  label: string;
  available: string[];
}

/** Permissions on one more project of a session, or for a session that the owner types in. */
export function AddGrant({ session, onClose }: { session?: AddTo; onClose: () => void }) {
  const props = useProps<GrantsProps>();
  const [saving, setSaving] = useState<string[] | null>(null);
  const projects = props.choice.projects.filter((project) => !session || session.available.includes(project.id));
  const [shownAlias] = useState(session?.shownAlias ?? props.noAliasShown);
  // one change may set both, so they are one state beside the form
  const [start] = useState(() => ({ host: props.knownHosts[0] ?? "custom", customHost: "", sessionId: "" }));
  const [who, setWho] = useState(start);
  const form = usePageForm(
    "/grants/author",
    {
      alias: session?.alias ?? "",
      project: projects[0]?.id ?? "",
      expiresAt: "",
      note: "",
      scopes: [] as string[],
    },
    {
      onSaved: onClose,
      edited: who.host !== start.host || who.customHost !== start.customHost || who.sessionId !== start.sessionId,
      hidden: { author: session?.author ?? "", shownAlias, returnTo: props.returnTo },
      send: (data) => (session ? data : { ...data, ...who, customHost: who.host === "custom" ? who.customHost : "" }),
    },
  );
  const paste = (value: string) => {
    const [host = "", ...rest] = value.trim().split(":");
    // a pasted "<host>:<session id>" of a known host fills both inputs
    if (rest.join(":") && props.knownHosts.includes(host)) setWho({ host, sessionId: rest.join(":"), customHost: "" });
    else setWho({ ...who, sessionId: value });
  };
  return (
    <WithPreset
      title={t(session ? "grants.modal.addProjectTitle" : "grants.authorOnly.title")}
      description={t("grants.authorOnly.help")}
      onClose={onClose}
      saving={saving}
      stop={() => setSaving(null)}
    >
      <Form form={form} className="max-w-none" save={t("grants.session.addProjectSubmit")}>
        <Parts
          inside
          parts={[
            {
              key: "session",
              title: tabTitle(t("grants.tab.session"), ["authorAlias", "authorProject", "authorExpiresAt", "authorNote"].map(form.error)),
              keep: true,
              content: (
                <>
                  {session ? (
                    <Facts items={[[t("grants.author"), session.label]]} />
                  ) : (
                    <>
                      <Field label={t("grants.host.label")}>
                        {(control) => (
                          <Select
                            {...control}
                            name="host"
                            value={who.host}
                            onChange={(event) => setWho({ ...who, host: event.target.value })}
                            required
                            options={[
                              ...props.knownHosts.map((host) => ({ value: host, label: hostName(host) })),
                              { value: "custom", label: t("grants.host.custom") },
                            ]}
                          />
                        )}
                      </Field>
                      {who.host === "custom" && (
                        <Field label={t("grants.host.customLabel")}>
                          {(control) => (
                            <Input
                              {...control}
                              name="customHost"
                              value={who.customHost}
                              onChange={(event) => setWho({ ...who, customHost: event.target.value })}
                              required
                              spellCheck={false}
                              placeholder={t("grants.host.customPlaceholder")}
                            />
                          )}
                        </Field>
                      )}
                      <Field label={t("grants.sessionId.label")}>
                        {(control) => (
                          <Input
                            {...control}
                            name="sessionId"
                            value={who.sessionId}
                            onChange={(event) => paste(event.target.value)}
                            required
                            spellCheck={false}
                            placeholder={t("grants.sessionId.placeholder")}
                          />
                        )}
                      </Field>
                    </>
                  )}
                  <Field label={t("grants.session.alias")} hint={t("grants.session.aliasHint")} error={form.error("authorAlias")}>
                    {(control) => <Input {...control} {...form.bind("alias")} maxLength={80} />}
                  </Field>
                  <Field label={t("common.project")} error={form.error("authorProject")}>
                    {(control) => (
                      <Select
                        {...control}
                        {...form.bind("project")}
                        required
                        options={projects.map((project) => ({ value: project.id, label: project.displayName }))}
                      />
                    )}
                  </Field>
                  <ExpiryField
                    value={form.data.expiresAt}
                    onChange={(value) => form.set("expiresAt", value)}
                    error={form.error("authorExpiresAt")}
                  />
                  <Field label={t("grants.note")} error={form.error("authorNote")}>
                    {(control) => <Input {...control} {...form.bind("note")} maxLength={500} />}
                  </Field>
                </>
              ),
            },
            {
              key: "scopes",
              title: tabTitle(t("grants.scopes"), [form.error("authorScopes")]),
              keep: true,
              content: (
                <FieldGroup
                  className="grid-cols-[minmax(0,1fr)] gap-2 [&>legend]:sr-only"
                  legend={t("grants.scopes")}
                  error={form.error("authorScopes")}
                >
                  <ScopePicker
                    scopes={props.scopes}
                    provided={props.providedPresets}
                    presets={props.presets}
                    value={form.data.scopes}
                    onChange={(scopes) => form.set("scopes", scopes)}
                    expiry
                    onPreset={fillExpiry((value) => form.set("expiresAt", value))}
                    extra={<Button onClick={() => setSaving(form.data.scopes)}>{t("grants.presets.saveCurrent")}</Button>}
                  />
                </FieldGroup>
              ),
            },
          ]}
        />
      </Form>
    </WithPreset>
  );
}
