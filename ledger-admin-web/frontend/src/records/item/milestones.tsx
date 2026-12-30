// SPDX-License-Identifier: AGPL-3.0-or-later
import { X } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { postOnce } from "@/lib/requests";
import type { Refusal } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Select } from "@/ui/field";
import type { Action } from "@/ui/menu";
import { Names } from "@/ui/more";
import { claimRefusal, RefusalNotice } from "@/ui/refusal";
import { Notice, Status } from "@/ui/status";
import { None, TextLink } from "@/ui/text";
import type { ItemPage, Milestone } from "./types";

interface Target {
  action: string;
  id: string;
  projectId: string;
  kind: "issue" | "spec" | "task";
}

const Name = ({ milestone, target }: { milestone: Milestone; target: Target }) => (
  <TextLink href={href("/milestones/workspace", { project: target.projectId, milestoneId: milestone.id, kind: target.kind })}>{milestone.name}</TextLink>
);

/**
 * The linked milestones, each with its unlinking, and the choice of another one. A choice links at once and can be taken back
 * here; unlinking a milestone that takes no more links asks first, because it cannot be taken back.
 */
function Links({ target }: { target: Target }) {
  const page = useProps<ItemPage & Refusal & { milestoneFormFailed?: boolean | null }>();
  const [last, setLast] = useState<{ name: string; removed: boolean }>();
  const [asking, setAsking] = useState<string>();
  const send = (name: string, removed: boolean) => {
    setLast({ name, removed });
    setAsking(undefined);
    const fields: Record<string, string> = { id: target.id, name, ...(removed ? { remove: "true" } : {}) };
    if (postOnce(target.action, fields, { preserveScroll: true, preserveState: true })) claimRefusal();
  };
  // told only when the page that came back shows it
  const done = last && !page.milestoneFormFailed && page.linkedMilestones.some((one) => one.name === last.name) !== last.removed ? last : undefined;
  const undoable = done && (!done.removed || page.availableMilestones.some((one) => one.name === done.name));
  return (
    <div className="space-y-4">
      <ButtonLink href={href("/milestones", { project: target.projectId })}>{t("milestones.openPage")}</ButtonLink>
      {page.milestoneFormFailed && page.formErrorDetail && <RefusalNotice detail={page.formErrorDetail} outdated={page.formOutdated} />}
      {done && (
        <Notice tone="good" live actions={undoable && <Button onClick={() => send(done.name, !done.removed)}>{t("milestones.undo")}</Button>}>
          {t(done.removed ? "milestones.unlinkedDone" : "milestones.linkedDone", done.name)}
        </Notice>
      )}
      {page.availableMilestones.length > 0 && (
        <Select
          aria-label={t("milestones.link")}
          value=""
          onChange={(event) => send(event.target.value, false)}
          options={[{ value: "", label: t("milestones.link") }, ...page.availableMilestones.map((milestone) => ({ value: milestone.name, label: milestone.name }))]}
        />
      )}
      {page.linkedMilestones.length > 0 && (
        <ul>
          {page.linkedMilestones.map((milestone) => (
            <li key={milestone.id}>
              {/* the state follows the last word of a long name, and the unlinking stays on the same line */}
              <div className="flex items-center gap-2">
                <span className="min-w-0 flex-1 wrap-anywhere">
                  <Name milestone={milestone} target={target} />
                  {milestone.status !== "ACTIVE" && (
                    <>
                      {" "}
                      <Status tone="neutral" className="ml-1">
                        {label("milestoneStatus", milestone.status)}
                      </Status>
                    </>
                  )}
                </span>
                <Button
                  look="ghost"
                  className="shrink-0 text-muted"
                  aria-label={t("milestones.unlinkNamed", milestone.name)}
                  icon={<X />}
                  onClick={() => (milestone.status === "ACTIVE" ? send(milestone.name, true) : setAsking(milestone.name))}
                >
                  {t("milestones.unlinkConfirm.submit")}
                </Button>
              </div>
              {asking === milestone.name && (
                <Notice
                  tone="warn"
                  live
                  title={t("milestones.unlinkConfirm", milestone.name)}
                  actions={
                    <>
                      <Button look="danger" onClick={() => send(milestone.name, true)}>
                        {t("milestones.unlinkConfirm.submit")}
                      </Button>
                      <Button onClick={() => setAsking(undefined)}>{t("common.cancel")}</Button>
                    </>
                  }
                >
                  {t("milestones.unlinkClosed")}
                </Notice>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/**
 * The milestones of a record: the newest one for its properties, and the action and dialog that link and unlink them. The
 * properties show the newest and give the others on request, in their own place: a popup is not opened over a popup.
 */
export function useMilestoneLinks(target: Target): { names: ReactNode; action: Action; dialog: ReactNode } {
  const { linkedMilestones } = useProps<ItemPage>();
  const [open, setOpen] = useState(false);
  return {
    names: linkedMilestones.length > 0 ? (
      <div className="wrap-anywhere">
        <Names
          first={1}
          items={linkedMilestones.map((milestone) => (
            <Name key={milestone.id} milestone={milestone} target={target} />
          ))}
        />
      </div>
    ) : (
      <None />
    ),
    action: { label: t("milestones.title"), onSelect: () => setOpen(true) },
    dialog: (
      <Dialog open={open} onClose={() => setOpen(false)} title={t("milestones.title")}>
        <Links target={target} />
      </Dialog>
    ),
  };
}
