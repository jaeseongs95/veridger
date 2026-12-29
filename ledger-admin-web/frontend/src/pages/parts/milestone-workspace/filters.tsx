// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { type LabelKind, label } from "@/lib/labels";
import { href } from "@/lib/links";
import { anyOption } from "@/records/filters";
import { Select } from "@/ui/field";
import type { WorkspaceProps } from "./types";

export function WorkspaceFilters() {
  const { milestone, project, kind, q, view, views = [], shown, runStates = [], runSources = [] } = useProps<WorkspaceProps>();
  const { Filters, device } = useKit();
  const keep = { milestoneId: milestone.id, project, kind };
  // the name of the choice stands beside it, so "any" does not repeat it
  const any = (kindOfLabel: LabelKind, values: string[]) => [anyOption(), ...values.map((value) => ({ value, label: label(kindOfLabel, value) }))];
  if (kind === "test_run") {
    return (
      <Filters
        path="/milestones/workspace"
        keep={keep}
        filters={[
          { type: "select", name: "runState", label: t("common.state"), value: shown.runState, options: any("testRunState", runStates) },
          { type: "select", name: "runSource", label: t("tests.runs.source"), value: shown.runSource, options: any("testRunSource", runSources) },
        ]}
      />
    );
  }
  const search = { name: "q", label: t("ui.findInList"), value: q };
  const options = views.map((one) => ({ value: one.token, label: t(`milestones.view.${one.token}`, one.count) }));
  // a phone would hide the one choice in a sheet behind a button that does not say what is chosen, so the choice itself stands there
  if (device === "phone") {
    return (
      <Filters path="/milestones/workspace" keep={{ ...keep, view }} search={{ ...search, label: t("milestones.find") }} filters={[]}>
        <Select
          aria-label={t("milestones.view")}
          className="w-36 shrink-0"
          value={view ?? ""}
          options={options}
          onChange={(event) => router.get(href("/milestones/workspace", { ...keep, q, view: event.target.value }), {}, { preserveState: true, preserveScroll: true })}
        />
      </Filters>
    );
  }
  return (
    <Filters
      path="/milestones/workspace"
      keep={keep}
      search={search}
      filters={[{ type: "select", name: "view", label: t("milestones.view"), value: view ?? null, required: true, options }]}
    />
  );
}
