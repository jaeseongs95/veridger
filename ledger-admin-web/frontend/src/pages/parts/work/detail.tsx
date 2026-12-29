// SPDX-License-Identifier: AGPL-3.0-or-later
// The page of one issue, specification or task: its header, its properties and the parts that all have.
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { useMilestoneLinks } from "@/records/item/milestones";
import { Deliverables, RecentChanges, TextSection, Verification, Who } from "@/records/item/sections";
import { useStatusChange } from "@/records/item/status";
import { Tests } from "@/records/item/tests";
import type { Change, Deliverable, ItemPage } from "@/records/item/types";
import { Facts, Section } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { CopyText, Evidence, TextLink, Time } from "@/ui/text";
import { NoStatusChange, StatusRefusal } from "./status-closed";

export interface WorkItem {
  id: string;
  projectId: string;
  title: string;
  originRef?: string | null;
  originQuote?: string | null;
  ownerActorId: string | null;
  version: number;
  createdAt: string;
  updatedAt: string;
  createdBy: string;
  completedBy?: string | null;
  deliverables: Deliverable[];
}

interface Props {
  item: WorkItem;
  kind: "issue" | "spec" | "task";
  list: string;
  badges: ReactNode;
  actions?: Action[];
  /** Properties that only this kind of record has, after the project. */
  facts?: ([string, ReactNode] | false)[];
  texts: { title: string; text: string | null }[];
  /** Parts after the texts and before the origin. */
  extra?: ReactNode;
  links: ReactNode[];
  changes: Change[];
}

export function WorkDetail({ item, kind, list, badges, actions = [], facts = [], texts, extra, links, changes }: Props) {
  const { verification, testsCard } = useProps<ItemPage>();
  const { Page, Detail } = useKit();
  const names = useNames();
  const status = useStatusChange();
  const path = `/${kind}s`;
  const milestones = useMilestoneLinks({ action: kind === "issue" ? `${path}/${encodeURIComponent(item.id)}/milestones` : `${path}/milestones`, id: item.id, projectId: item.projectId, kind });
  return (
    <Page
      title={item.title}
      subtitle={item.id}
      back={{ href: href(path, { project: item.projectId }), label: list }}
      badges={badges}
      primary={status.action}
      actions={[...actions, milestones.action]}
    >
      <Detail
        aside={
          <>
            <Facts
              items={[
                [t("col.id"), <CopyText key="id" text={item.id} />],
                [t("common.project"), <TextLink key="project" href={href("/", { project: item.projectId })}>{names.project(item.projectId)}</TextLink>],
                ...facts,
                [t("milestones.related"), milestones.names],
                [t("common.owner"), <Who key="owner" id={item.ownerActorId} />],
                [t("item.createdBy"), <Who key="createdBy" id={item.createdBy} at={item.createdAt} />],
                !!item.completedBy && [t("task.completedBy"), <Who key="completedBy" id={item.completedBy} />],
                [t("col.version"), item.version],
                [t("col.created"), <Time key="created" at={item.createdAt} full />],
                [t("col.updated"), <Time key="updated" at={item.updatedAt} full />],
              ]}
            />
            <NoStatusChange />
          </>
        }
      >
        <StatusRefusal />
        {texts.map((one) => (
          <TextSection key={one.title} title={one.title} text={one.text} />
        ))}
        {extra}
        {(item.originRef || item.originQuote) && (
          <Section title={t("task.origin")}>
            {item.originRef && (
              <p>
                <Evidence address={item.originRef} />
              </p>
            )}
            {item.originQuote && <blockquote className="max-w-[80ch] border-l-2 pl-4 whitespace-pre-wrap text-muted">{item.originQuote}</blockquote>}
          </Section>
        )}
        <Deliverables items={item.deliverables} />
        {verification && <Verification state={verification} id={item.id} />}
        {testsCard && <Tests card={testsCard} />}
        {links.length > 0 && (
          <Section title={t("item.links")} count={links.length}>
            <ul className="space-y-2">{links}</ul>
          </Section>
        )}
        <RecentChanges changes={changes} entity={kind} id={item.id} projectId={item.projectId} />
      </Detail>
      {status.dialog}
      {milestones.dialog}
    </Page>
  );
}
