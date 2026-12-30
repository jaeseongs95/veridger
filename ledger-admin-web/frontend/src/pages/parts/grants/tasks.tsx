// SPDX-License-Identifier: AGPL-3.0-or-later
// What the owner is doing now. Only one dialog is open at a time.
import { Plus } from "lucide-react";
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { PageProps } from "@/devices/kit";
import { GrantView } from "./detail";
import { AddGrant, type AddTo, EditGrant } from "./grant-dialogs";
import type { GrantsProps, ProjectGrant } from "./model";
import { PresetsDialog } from "./presets-dialog";
import { AliasDialog, DeleteDialog, type Revocation, RevokeDialog } from "./session-dialogs";

export type Task =
  | { kind: "view"; author: string; grant: ProjectGrant }
  | { kind: "edit"; author: string; grant: ProjectGrant }
  | { kind: "add"; session?: AddTo }
  | { kind: "alias"; author: string; label: string; alias: string | null; shownAlias: string }
  | ({ kind: "revoke" } & Revocation)
  | { kind: "delete"; author: string; label: string; sessionNo: number; count: number }
  | { kind: "presets" };

/** The actions of the page and the dialog of the task that is under way. */
export function useTasks() {
  const props = useProps<GrantsProps>();
  const [task, setTask] = useState<Task | null>(null);
  const close = () => setTask(null);
  const dialog =
    task === null ? null : task.kind === "view" ? (
      <GrantView grant={task.grant} onEdit={() => setTask({ ...task, kind: "edit" })} onClose={close} />
    ) : task.kind === "edit" ? (
      <EditGrant
        author={task.author}
        grant={task.grant}
        onClose={close}
        onRevoke={() =>
          setTask({
            kind: "revoke",
            author: task.author,
            label: props.sessionDetail?.label ?? task.author,
            project: { id: task.grant.project, name: props.projectNames[task.grant.project] ?? task.grant.project },
            count: task.grant.scopeCount,
          })
        }
      />
    ) : task.kind === "add" ? (
      <AddGrant session={task.session} onClose={close} />
    ) : task.kind === "alias" ? (
      <AliasDialog {...task} onClose={close} />
    ) : task.kind === "revoke" ? (
      <RevokeDialog {...task} onClose={close} />
    ) : task.kind === "delete" ? (
      <DeleteDialog {...task} onClose={close} />
    ) : (
      <PresetsDialog onClose={close} />
    );
  const page: Pick<PageProps, "title" | "description" | "primary" | "actions"> = {
    title: t("nav.grants"),
    description: t("grants.subtitle"),
    primary: { label: t("grants.grantNew"), icon: <Plus />, onSelect: () => setTask({ kind: "add" }) },
    actions: [{ label: t("grants.presets.manage", props.presets.length), onSelect: () => setTask({ kind: "presets" }) }],
  };
  return { task, setTask, dialog, page };
}
