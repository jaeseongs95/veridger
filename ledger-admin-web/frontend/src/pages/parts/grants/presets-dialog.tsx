// SPDX-License-Identifier: AGPL-3.0-or-later
// The saved presets: their list, one form and one question, in one dialog.
import { Plus } from "lucide-react";
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { SearchBox } from "@/records/controls";
import { NoMatch } from "@/records/list";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Form, LeaveButton, usePageForm } from "@/ui/form";
import { Empty } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Notice } from "@/ui/status";
import { type GrantPreset, type GrantsProps } from "./model";
import { PresetForm } from "./preset-form";

type View = { kind: "list" } | { kind: "edit"; preset?: GrantPreset } | { kind: "delete"; preset: GrantPreset };

function DeletePreset({ preset, back }: { preset: GrantPreset; back: () => void }) {
  const { returnTo } = useProps<GrantsProps>();
  const form = usePageForm("/grants/presets/delete", {}, { onSaved: back, hidden: { presetId: preset.id, version: String(preset.version), name: preset.name, returnTo } });
  return (
    <Form form={form} save={t("grants.presets.delete.submit")} look="danger" extra={<LeaveButton then={back} />}>
      <Notice tone="bad" title={preset.name}>
        {t("grants.presets.delete.impact")}
      </Notice>
    </Form>
  );
}

export function PresetsDialog({ onClose }: { onClose: () => void }) {
  const { presets } = useProps<GrantsProps>();
  const [view, setView] = useState<View>({ kind: "list" });
  const [search, setSearch] = useState("");
  const found = presets.filter((preset) => preset.name.toLowerCase().includes(search.trim().toLowerCase()));
  const { shown, more } = useFew(found, 6);
  const back = () => setView({ kind: "list" });
  const add = (
    <Button icon={<Plus />} onClick={() => setView({ kind: "edit" })}>
      {t("grants.newPreset")}
    </Button>
  );
  const title =
    view.kind === "list" ? t("grants.presets.title") : view.kind === "delete" ? t("grants.presets.delete.title") : t(view.preset ? "grants.presets.editor.editTitle" : "grants.presets.editor.addTitle");
  return (
    <Dialog open onClose={onClose} title={title} description={view.kind === "list" ? t("grants.presets.subtitle") : undefined} wide>
      {view.kind === "edit" && <PresetForm preset={view.preset} onDone={back} onCancel={back} />}
      {view.kind === "delete" && <DeletePreset preset={view.preset} back={back} />}
      {view.kind === "list" &&
        (presets.length === 0 ? (
          <Empty title={t("grants.presets.emptyTitle")} action={add}>
            {t("grants.presets.emptyHelp")}
          </Empty>
        ) : (
          <div className="space-y-3">
            <div className="flex items-center justify-between gap-2">
              <span className="text-muted">{t("grants.presets.count", presets.length)}</span>
              {add}
            </div>
            {presets.length > 8 && <SearchBox live label={t("ui.findByName")} value={search} onSearch={setSearch} />}
            {found.length === 0 && <NoMatch onReset={() => setSearch("")} />}
            <ul className="divide-y rounded-md border empty:hidden">
              {shown.map((preset) => (
                <li key={preset.id} className="space-y-2 p-3">
                  <div className="flex flex-wrap items-center gap-2">
                    <h3 className="max-w-full min-w-0 truncate font-semibold" title={preset.name}>{preset.name}</h3>
                    <Badge>{t("grants.presets.scopeCount", preset.scopes.length)}</Badge>
                    {preset.defaultExpiryDays !== null && <Badge>{t("grants.presets.expiryDays", preset.defaultExpiryDays)}</Badge>}
                    {preset.hasSensitiveScopes && <Badge tone="warn">{t("grants.presets.sensitiveBadge")}</Badge>}
                  </div>
                  {/* one line each: the whole texts are in the form that editing opens */}
                  {preset.description && (
                    <p className="truncate text-sm text-muted" title={preset.description}>
                      {preset.description}
                    </p>
                  )}
                  <p className="truncate text-sm" title={preset.scopes.map((name) => label("scope", name)).join(" · ")}>
                    {preset.scopes.map((name) => label("scope", name)).join(" · ")}
                  </p>
                  <div className="flex gap-2">
                    <Button aria-label={`${t("projects.action.edit")}: ${preset.name}`} onClick={() => setView({ kind: "edit", preset })}>
                      {t("projects.action.edit")}
                    </Button>
                    <Button look="danger" aria-label={`${t("grants.presets.action.delete")}: ${preset.name}`} onClick={() => setView({ kind: "delete", preset })}>
                      {t("grants.presets.action.delete")}
                    </Button>
                  </div>
                </li>
              ))}
            </ul>
            {more}
          </div>
        ))}
    </Dialog>
  );
}
