// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronDown, Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import type { ProjectChoice } from "@/lib/types";
import { SearchBox } from "@/records/controls";
import { NeedsProject, NoMatch } from "@/records/list";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Empty, Tabs } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { Badge } from "@/ui/status";
import { MilestoneForm } from "../parts/milestones/form";
import { type Target, useLifecycle } from "../parts/milestones/lifecycle";
import { type Readiness, showsReadiness } from "../parts/milestones/model";
import { MilestoneRecords } from "../parts/milestones/records";

interface Props {
  choice: ProjectChoice & { selectedInactive: boolean };
  statusTab: string;
  milestones?: Readiness[];
  activeCount?: number;
  closedCount?: number;
  archivedCount?: number;
  /** "id:version" of the ones that were selected when a change of many was refused. */
  chosenMilestones?: string[];
}

function Milestones({ editing, edit }: { editing: Readiness | "new" | null; edit: (next: Readiness | "new" | null) => void }) {
  const { choice, statusTab, milestones = [], activeCount = 0, closedCount = 0, archivedCount = 0, chosenMilestones } = useProps<Props>();
  const project = choice.selected ?? "";
  const fields = { project, tab: statusTab };
  // after a refused change of many the ones that somebody else changed meanwhile are chosen no longer
  const kept = () => new Set<string | number>(milestones.filter((m) => chosenMilestones?.includes(`${m.id}:${m.version}`)).map((m) => m.id));
  const [selected, setSelected] = useState<ReadonlySet<string | number>>(kept);
  const [refused, setRefused] = useState(chosenMilestones);
  if (chosenMilestones !== refused) {
    setRefused(chosenMilestones);
    if (chosenMilestones) setSelected(kept());
  }
  const lifecycle = useLifecycle({ action: "/milestones/status", fields, onSaved: () => setSelected(new Set()) });
  const chosen = milestones.filter((m) => selected.has(m.id));
  // a quick selection says how many it takes, and one that would take nothing cannot be chosen
  const quick = (key: string, rows: Readiness[]) => ({ label: t(key, rows.length), disabled: rows.length === 0, onSelect: () => setSelected(new Set(rows.map((m) => m.id))) });
  // the server sends every milestone of the tab, so the name is searched here; a quick selection takes what the search shows
  const [text, setText] = useState("");
  const found = text ? milestones.filter((m) => m.name.toLowerCase().includes(text.toLowerCase())) : milestones;
  const { device } = useKit();
  const toggle = (id: string | number) => {
    const next = new Set(selected);
    if (!next.delete(id)) next.add(id);
    setSelected(next);
  };
  const setAll = (ids: (string | number)[], on: boolean) => {
    const next = new Set(selected);
    for (const id of ids) {
      if (on) next.add(id);
      else next.delete(id);
    }
    setSelected(next);
  };
  const tabs = [
    { token: "ALL", name: t("milestones.tab.everything"), count: activeCount + closedCount + archivedCount },
    { token: "ACTIVE", name: label("milestoneStatus", "ACTIVE"), count: activeCount },
    { token: "CLOSED", name: label("milestoneStatus", "CLOSED"), count: closedCount },
    { token: "ARCHIVED", name: label("milestoneStatus", "ARCHIVED"), count: archivedCount },
  ];
  const bulk: { target: Target; label: string; shown: boolean }[] = [
    { target: "CLOSED", label: t("milestones.action.close"), shown: statusTab === "ACTIVE" || statusTab === "ALL" },
    { target: "ARCHIVED", label: t("milestones.action.archive"), shown: statusTab !== "ARCHIVED" },
    { target: "ACTIVE", label: t("milestones.action.restore"), shown: statusTab !== "ACTIVE" },
  ];
  return (
    <>
      <div className="flex items-end gap-2">
        <Tabs label={t("milestones.statusTabs")} className="min-w-0 flex-1" tabs={tabs.map((tab) => ({ label: tab.name, count: tab.count, href: href("/milestones", { project, status: tab.token }), current: statusTab === tab.token }))} />
        {/* a phone gives the adding no line of its own above the list */}
        {device === "phone" && <Button label={t("milestones.add")} icon={<Plus />} onClick={() => edit("new")} />}
      </div>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <SearchBox live label={t("milestones.search")} value={text} onSearch={setText} className="min-w-40 flex-1 sm:w-64 sm:flex-none" />
        {/* many are chosen at once from here, before any one is */}
        {found.length > 0 && (
          <Menu
            label={t("milestones.select.menu")}
            trigger={
              <Button>
                {t("milestones.select.menu")}
                <ChevronDown aria-hidden="true" className="size-4" />
              </Button>
            }
            actions={[
              quick("milestones.select.ready", found.filter((m) => showsReadiness(m) && m.readinessState === "READY_TO_CLOSE")),
              quick("milestones.select.empty", found.filter((m) => m.readinessState === "EMPTY")),
              quick("milestones.select.all", found),
            ]}
          />
        )}
        <span className="text-sm text-muted">{t("milestones.order")}</span>
      </div>
      {choice.selectedInactive && <Badge tone="warn">{t("projects.inactive")}</Badge>}
      {chosen.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <output className="font-medium">
            {t("milestones.select.count", chosen.length)}
          </output>
          {/* a phone keeps the way out beside the count, and the changes together on the line below */}
          <div className={cx("flex flex-wrap gap-2", device === "phone" && "order-last basis-full")}>
            {bulk
              .filter((one) => one.shown)
              .map((one) => {
                // the chosen ones that have the status already are not changed, so they are not counted
                const changing = chosen.filter((m) => m.status !== one.target).length;
                return (
                  <Button key={one.target} disabled={changing === 0} onClick={() => lifecycle.changeMany(one.target, chosen)}>
                    {t("milestones.select.bulk", one.label, changing)}
                  </Button>
                );
              })}
          </div>
          <Button look="ghost" className={device === "phone" ? "ml-auto" : undefined} onClick={() => setSelected(new Set())}>
            {t("milestones.select.clear")}
          </Button>
        </div>
      )}
      <MilestoneRecords
        project={project}
        milestones={found}
        empty={milestones.length > 0 ? <NoMatch onReset={() => setText("")} /> : <Empty title={t("milestones.empty")} />}
        showStatus={statusTab === "ALL"}
        selected={selected}
        toggle={toggle}
        setAll={setAll}
        actions={(m) => [
          { label: t("common.edit"), onSelect: () => edit(m) },
          m.status === "ACTIVE"
            ? { label: t("milestones.action.close"), onSelect: () => lifecycle.changeOne("CLOSED", m) }
            : { label: t("milestones.action.restore"), onSelect: () => lifecycle.changeOne("ACTIVE", m) },
          m.status !== "ARCHIVED" && { label: t("milestones.action.archive"), onSelect: () => lifecycle.changeOne("ARCHIVED", m) },
        ]}
      />
      {editing === "new" && <MilestoneForm title={t("milestones.add")} action="/milestones" hidden={fields} onClose={() => edit(null)} />}
      {editing && editing !== "new" && (
        <MilestoneForm
          title={t("milestones.edit")}
          action="/milestones/edit"
          hidden={{ ...fields, milestoneId: editing.id, version: editing.version }}
          name={editing.name}
          description={editing.description}
          onClose={() => edit(null)}
        />
      )}
      {lifecycle.dialog}
    </>
  );
}

export default function MilestonesPage() {
  const { Page, device } = useKit();
  const { choice } = useProps<Props>();
  const [editing, edit] = useState<Readiness | "new" | null>(null);
  return (
    <Page title={t("nav.milestones")} primary={choice.selected && device !== "phone" ? { label: t("milestones.add"), icon: <Plus />, onSelect: () => edit("new") } : undefined}>
      <NeedsProject>
        <Milestones key={choice.selected} editing={editing} edit={edit} />
      </NeedsProject>
    </Page>
  );
}
