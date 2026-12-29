// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { useConfirm } from "@/ui/confirm";
import { Tabs } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { CarryOverDialog, LinkAllDialog } from "../parts/milestone-workspace/case-dialogs";
import { WorkspaceFilters } from "../parts/milestone-workspace/filters";
import { ItemDialog } from "../parts/milestone-workspace/item-dialog";
import { LinkDialog } from "../parts/milestone-workspace/link-dialog";
import { CaseRows, DroppedRows, ItemRows } from "../parts/milestone-workspace/rows";
import { CodeCoverage, RunRows } from "../parts/milestone-workspace/runs";
import { Summary } from "../parts/milestone-workspace/summary";
import { isItemKind, type WorkspaceProps } from "../parts/milestone-workspace/types";
import { MilestoneForm } from "../parts/milestones/form";
import { useLifecycle } from "../parts/milestones/lifecycle";
import { workspaceHref } from "../parts/milestones/model";

type Open = "edit" | "item" | "link" | "linkAll" | "carryOver" | null;

export default function MilestoneWorkspace() {
  const props = useProps<WorkspaceProps>();
  const { milestone: m, project, projectName, kind, tabs, tests, view, shownParameters, caseSources = [], dropped = 0 } = props;
  const { Page, Pager } = useKit();
  const [dialog, setDialog] = useState<Open>(null);
  const close = () => setDialog(null);
  const lifecycle = useLifecycle({ action: "/milestones/workspace/status", fields: shownParameters });
  const confirm = useConfirm();
  const open = m.status === "ACTIVE";
  const ownKind = isItemKind(kind);
  const kindName = ownKind ? label("entity", kind) : "";
  const cases = open && kind === "test_case";
  const unlink = (id: string) =>
    confirm.ask({
      title: t("milestones.unlinkConfirm", id),
      body: t("milestones.unlinkConfirm.body"),
      submit: t("milestones.unlinkConfirm.submit"),
      action: "/milestones/workspace/relationships",
      fields: { ...shownParameters, itemId: id, remove: "true" },
    });
  // what is left of a kind stands on its tab; a tab with nothing left shows how many it has
  const left: Record<string, number> = { issue: m.openIssues, task: m.openTasks, spec: m.openSpecs, test_case: tests.enabled && tests.gateEnabled ? tests.unmet : 0 };
  const tabOf = (tab: { kind: string; count: number }) => {
    const name = t(`milestones.tabs.${tab.kind}`);
    const open = left[tab.kind] ?? 0;
    return {
      ...(open > 0 ? { label: t("milestones.tabs.left", name, open) } : { label: name, count: tab.count }),
      href: workspaceHref(project, m.id, { kind: tab.kind }),
      current: tab.kind === kind,
    };
  };
  const rows = (kind === "test_run" ? props.runs : kind === "test_case" ? (view === "dropped" ? props.droppedCases : props.cases) : props.items) ?? [];
  // why something cannot be done here or what the list leaves out, together on one line above it
  const notes = [
    !open && <span key="readOnly">{t("milestones.readOnly")}</span>,
    kind === "test_case" && !tests.gateEnabled && <span key="gateOff">{t("milestones.tests.gateOffNote")}</span>,
    kind === "test_case" && dropped > 0 && view !== "dropped" && (
      <span key="dropped">
        {t("milestones.dropped.some", dropped)} <TextLink href={workspaceHref(project, m.id, { kind, view: "dropped" })}>{t("milestones.dropped.show")}</TextLink>
      </span>
    ),
    kind === "test_case" && view === "dropped" && <span key="hint">{t("milestones.dropped.hint")}</span>,
  ].filter(Boolean);
  return (
    <Page
      title={m.name}
      subtitle={projectName}
      back={{ href: href("/milestones", { project }), label: t("nav.milestones") }}
      badges={
        <>
          <Badge state={m.status}>{label("milestoneStatus", m.status)}</Badge>
          {open && m.readinessState !== "BLOCKED" && <Badge state={m.readinessState}>{label("milestoneReadiness", m.readinessState)}</Badge>}
        </>
      }
      primary={open && ownKind ? { label: t("milestones.createItem", kindName), icon: <Plus />, onSelect: () => setDialog("item") } : undefined}
      actions={[
        open && ownKind && { label: t("milestones.linkExisting", kindName), onSelect: () => setDialog("link") },
        cases && caseSources.length > 0 && { label: t("milestones.tests.carryOver"), onSelect: () => setDialog("carryOver") },
        cases && { label: t("milestones.tests.linkAll"), onSelect: () => setDialog("linkAll") },
        { label: t("common.edit"), onSelect: () => setDialog("edit") },
        open
          ? { label: t("milestones.action.close"), onSelect: () => lifecycle.changeOne("CLOSED", m) }
          : { label: t("milestones.action.restore"), onSelect: () => lifecycle.changeOne("ACTIVE", m) },
        m.status !== "ARCHIVED" && { label: t("milestones.action.archive"), onSelect: () => lifecycle.changeOne("ARCHIVED", m) },
      ]}
    >
      <Summary />
      <Tabs
        label={t("milestones.contentTabs")}
        tabs={tabs.map(tabOf)}
      />
      <WorkspaceFilters />
      {notes.length > 0 && <p className="flex flex-wrap gap-x-4 gap-y-1 text-sm text-muted">{notes}</p>}
      {kind === "test_run" && props.coverage && <CodeCoverage coverage={props.coverage} />}
      {ownKind && <ItemRows unlink={unlink} />}
      {kind === "test_case" && (view === "dropped" ? <DroppedRows /> : <CaseRows />)}
      {kind === "test_run" && <RunRows />}
      <Pager paging={props.paging} total={props.total} shown={rows.length} />
      {kind === "test_run" && (
        <p className="text-sm text-muted">
          {t("milestones.runs.rule")} {!tests.ciCounted && t("milestones.runs.ciOff")}
        </p>
      )}
      {dialog === "edit" && (
        <MilestoneForm
          title={t("milestones.edit")}
          action="/milestones/workspace/edit"
          hidden={{ ...shownParameters, version: m.version }}
          name={m.name}
          description={m.description}
          onClose={close}
        />
      )}
      {dialog === "item" && <ItemDialog onClose={close} />}
      {dialog === "link" && <LinkDialog onClose={close} />}
      {dialog === "linkAll" && <LinkAllDialog onClose={close} />}
      {dialog === "carryOver" && <CarryOverDialog onClose={close} />}
      {lifecycle.dialog}
      {confirm.dialog}
    </Page>
  );
}
