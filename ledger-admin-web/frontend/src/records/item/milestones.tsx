// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { X } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Select } from "@/ui/field";
import type { Action } from "@/ui/menu";
import { claimRefusal, RefusalNotice } from "@/ui/refusal";
import { Status } from "@/ui/status";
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

/** The linked milestones with a cross each, and the choice of another one. A choice links it at once. */
function Links({ target }: { target: Target }) {
  const page = useProps<ItemPage & Refusal & { milestoneFormFailed?: boolean | null }>();
  const send = (fields: Record<string, string>) => {
    router.post(target.action, { id: target.id, ...fields }, { preserveScroll: true, preserveState: true });
    claimRefusal();
  };
  return (
    <div className="space-y-4">
      {page.milestoneFormFailed && page.formErrorDetail && <RefusalNotice detail={page.formErrorDetail} outdated={page.formOutdated} />}
      {page.linkedMilestones.length > 0 && (
        <ul>
          {page.linkedMilestones.map((milestone) => (
            <li key={milestone.id} className="flex items-center gap-2">
              <Name milestone={milestone} target={target} />
              {milestone.status !== "ACTIVE" && <Status tone="neutral">{label("milestoneStatus", milestone.status)}</Status>}
              <Button look="ghost" className="ml-auto" label={t("milestones.unlinkNamed", milestone.name)} icon={<X />} onClick={() => send({ name: milestone.name, remove: "true" })} />
            </li>
          ))}
        </ul>
      )}
      {page.availableMilestones.length > 0 && (
        <Select
          aria-label={t("milestones.link")}
          value=""
          onChange={(event) => send({ name: event.target.value })}
          options={[{ value: "", label: t("milestones.link") }, ...page.availableMilestones.map((milestone) => ({ value: milestone.name, label: milestone.name }))]}
        />
      )}
      <ButtonLink href={href("/milestones", { project: target.projectId })}>{t("nav.milestones")}</ButtonLink>
    </div>
  );
}

/** The milestones of a record: their names for its properties, and the action and dialog that link and unlink them. */
export function useMilestoneLinks(target: Target): { names: ReactNode; action: Action; dialog: ReactNode } {
  const { linkedMilestones } = useProps<ItemPage>();
  const [open, setOpen] = useState(false);
  return {
    names: linkedMilestones.length ? (
      <span className="flex flex-wrap gap-x-3">
        {linkedMilestones.map((milestone) => (
          <Name key={milestone.id} milestone={milestone} target={target} />
        ))}
      </span>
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
