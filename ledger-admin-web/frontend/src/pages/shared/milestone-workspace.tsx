// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, stateLabel } from "@/lib/labels";
import { href } from "@/lib/links";
import { ROW_SIZES } from "@/lib/rows";
import { useLimit } from "@/records/filters";
import { useConfirm } from "@/ui/confirm";
import { Button } from "@/ui/button";
import { Disclosure, Tabs } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { Badge } from "@/ui/status";
import { TextLink } from "@/ui/text";
import { CarryOverDialog, LinkAllDialog } from "../parts/milestone-workspace/case-dialogs";
import { WorkspaceFilters } from "../parts/milestone-workspace/filters";
import { ItemDialog } from "../parts/milestone-workspace/item-dialog";
import { LinkDialog } from "../parts/milestone-workspace/link-dialog";
import { CaseRows, DroppedRows, ItemRows } from "../parts/milestone-workspace/rows";
import { CodeCoverage, RunRows } from "../parts/milestone-workspace/runs";
import { Summary } from "../parts/milestone-workspace/summary";
import { isItemKind, leftByKind, type WorkspaceProps } from "../parts/milestone-workspace/types";
import { MilestoneForm } from "../parts/milestones/form";
import { useLifecycle } from "../parts/milestones/lifecycle";
import { workspaceHref } from "../parts/milestones/model";

type Open = "edit" | "item" | "link" | "linkAll" | "carryOver" | null;

export default function MilestoneWorkspace() {
  const props = useProps<WorkspaceProps>();
  const { milestone: m, project, projectName, kind, tabs, tests, view, shownParameters, caseSources = [], dropped = 0 } = props;
  const { Page, Pager, device } = useKit();
  const [dialog, setDialog] = useState<Open>(null);
  const close = () => setDialog(null);
  const lifecycle = useLifecycle({ action: "/milestones/workspace/status", fields: shownParameters });
  const confirm = useConfirm();
  const limit = useLimit();
  const open = m.status === "ACTIVE";
  // on a phone the ways to add an item stand at the head of the page: a line of their own pushed the first row below the screen
  const phone = device === "phone";
  const ownKind = isItemKind(kind);
  const kindName = ownKind ? label("entity", kind) : "";
  const cases = open && kind === "test_case";
  // the question names the record by its title too: the number alone sends the reader back to the list
  const about = (title: string, body: string) => (
    <>
      <p className="font-medium break-words text-ink">{title}</p>
      <p>{body}</p>
    </>
  );
  const unlinkCase = (id: string, title: string) =>
    confirm.ask({
      title: t("milestones.unlinkConfirm", id),
      body: about(title, t("milestones.unlinkConfirm.caseBody")),
      submit: t("milestones.unlinkConfirm.submit"),
      action: "/milestones/workspace/cases/unlink",
      fields: { ...shownParameters, itemId: id, operationKey: props.unlinkCaseKey ?? "" },
    });
  const unlink = (id: string, title: string) =>
    confirm.ask({
      title: t("milestones.unlinkConfirm", id),
      body: about(title, t("milestones.unlinkConfirm.body")),
      submit: t("milestones.unlinkConfirm.submit"),
      action: "/milestones/workspace/relationships",
      fields: { ...shownParameters, itemId: id, remove: "true" },
    });
  // what is left of a kind stands on its tab; a tab with nothing left shows how many it has, and says so
  const left = leftByKind(m, tests);
  const tabOf = (tab: { kind: string; count: number }) => {
    const name = t(`milestones.tabs.${tab.kind}`);
    const open = left[tab.kind] ?? 0;
    // the open tab is named like the others, so that the tabs do not move when another one is opened
    return {
      label: open > 0 ? t(tab.kind === "test_case" ? "milestones.tabs.unmet" : "milestones.tabs.left", name, open) : t("milestones.tabs.all", name, tab.count),
      href: workspaceHref(project, m.id, { kind: tab.kind, limit }),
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
        {t("milestones.dropped.some", dropped)} <TextLink inText href={workspaceHref(project, m.id, { kind, view: "dropped", limit })}>{t("milestones.dropped.show")}</TextLink>
      </span>
    ),
    kind === "test_case" && view === "dropped" && <span key="hint">{t("milestones.dropped.hint")}</span>,
    // what the gate leaves out is said above the runs that it marks
    kind === "test_run" && !tests.ciCounted && <span key="ciOff">{t("milestones.runs.ciOff")}</span>,
    // how the rows are ordered; the server has one order for each kind
    !phone && ownKind && <span key="order">{t(kind === "issue" ? "milestones.order.issues" : "milestones.order.items")}</span>,
    kind === "test_case" && <span key="order">{t("milestones.order.cases")}</span>,
    kind === "test_run" && <span key="order">{t("milestones.order")}</span>,
    // a resolved issue or a reported task reads like a finished one, so why it is among what is left is said
    isItemKind(kind) && view === "open" && <span key="waits">{t("milestones.view.waits", stateLabel(kind, kind === "issue" ? "RESOLVED" : "COMPLETED"))}</span>,
  ].filter(Boolean);
  const carry = caseSources.length > 0;
  const createItem = { label: t("milestones.createItem", kindName), icon: <Plus />, onSelect: () => setDialog("item") };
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
      // what concerns the milestone stands at its head, the same on every tab; what concerns the rows of a tab stands above them
      primary={phone && open && ownKind ? createItem : undefined}
      actions={[
        phone && open && ownKind && { label: t("milestones.linkExisting", kindName), onSelect: () => setDialog("link") },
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
      {((!phone && open && ownKind) || cases) && (
        <div className="flex flex-wrap gap-2">
          {!phone && open && ownKind && (
            <>
              <Button look="primary" icon={createItem.icon} onClick={createItem.onSelect}>
                {createItem.label}
              </Button>
              <Button onClick={() => setDialog("link")}>{t("milestones.linkExisting", kindName)}</Button>
            </>
          )}
          {/* linking hundreds of cases at once is not the thing people come for, so neither way is the marked one; a phone puts both behind one button */}
          {cases &&
            (device === "phone" && carry ? (
              <Menu
                label={t("milestones.tests.add")}
                trigger={<Button icon={<Plus />}>{t("milestones.tests.add")}</Button>}
                actions={[
                  { label: t("milestones.tests.linkAll"), onSelect: () => setDialog("linkAll") },
                  { label: t("milestones.tests.carryOver"), onSelect: () => setDialog("carryOver") },
                ]}
              />
            ) : (
              <>
                <Button onClick={() => setDialog("linkAll")}>{t("milestones.tests.linkAll")}</Button>
                {carry && <Button onClick={() => setDialog("carryOver")}>{t("milestones.tests.carryOver")}</Button>}
              </>
            ))}
        </div>
      )}
      <WorkspaceFilters />
      {(notes.length > 0 || kind === "test_case") && (
        <div className="flex flex-wrap items-start gap-x-4 gap-y-1">
          {notes.length > 0 && <p className="flex min-h-8 flex-wrap items-center gap-x-4 gap-y-1 text-sm text-muted touch:min-h-11">{notes}</p>}
          {/* how a case gets its state is asked before the states are read, so it stands above them, closed, on the line of the order */}
          {kind === "test_case" && view !== "dropped" && (
            <Disclosure plain title={t("milestones.runs.ruleTitle")}>
              <p className="text-sm text-muted">{t("milestones.runs.rule")}</p>
            </Disclosure>
          )}
        </div>
      )}
      {kind === "test_run" && props.coverage && <CodeCoverage coverage={props.coverage} />}
      {ownKind && <ItemRows unlink={unlink} />}
      {kind === "test_case" && (view === "dropped" ? <DroppedRows /> : <CaseRows unlink={open ? unlinkCase : undefined} />)}
      {kind === "test_run" && <RunRows />}
      <Pager paging={props.paging} total={props.total} shown={rows.length} sizes={ROW_SIZES} part />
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
