// SPDX-License-Identifier: AGPL-3.0-or-later
// The page of one issue, specification or task: its header, its properties and the parts that all have.
import { Flag, FlaskConical, ShieldCheck } from "lucide-react";
import type { ComponentProps, ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { type LinkGroup, RecordLinks } from "@/records/item/links";
import { useMilestoneLinks } from "@/records/item/milestones";
import { Deliverables, RecentChanges, TextParts, textPart, Verification, Who } from "@/records/item/sections";
import { useStatusChange } from "@/records/item/status";
import { Tests } from "@/records/item/tests";
import type { Change, Deliverable, ItemPage } from "@/records/item/types";
import { latestMilestone } from "@/records/list";
import { Facts, Section } from "@/ui/layout";
import { LongText } from "@/ui/more";
import type { Action } from "@/ui/menu";
import { Parts } from "@/ui/parts";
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
  /** A short text that stands above the others, such as the summary of a specification. */
  summary?: { title: string; text: string | null };
  texts: { title: string; text: string | null }[];
  /** Parts that only this kind of record has, after its texts. */
  parts?: ComponentProps<typeof Parts>["parts"];
  links: LinkGroup[];
  changes: Change[];
}

export function WorkDetail({ item, kind, list, badges, actions = [], facts = [], summary, texts, parts = [], links, changes }: Props) {
  const { verification, testsCard, linkedMilestones } = useProps<ItemPage>();
  const { Page, Detail } = useKit();
  const names = useNames();
  const status = useStatusChange();
  const path = `/${kind}s`;
  const linked = links.reduce((sum, group) => sum + group.items.length, 0);
  const milestones = useMilestoneLinks({ action: kind === "issue" ? `${path}/${encodeURIComponent(item.id)}/milestones` : `${path}/milestones`, id: item.id, projectId: item.projectId, kind });
  return (
    <Page
      title={item.title}
      subtitle={item.id}
      back={{ href: href(path, { project: item.projectId }), label: list }}
      badges={badges}
      primary={status.action}
      actions={actions}
    >
      <Detail
        panels={[
          verification && { key: "verification", title: t("verificationCard.title"), icon: <ShieldCheck />, hint: verification.total, wide: true, content: <Verification state={verification} id={item.id} /> },
          testsCard && {
            key: "tests-card",
            title: t("testsCard.title"),
            icon: <FlaskConical />,
            hint: testsCard.supported && testsCard.hasScope && `${testsCard.met}/${testsCard.members}`,
            wide: true,
            content: <Tests card={testsCard} />,
          },
          { key: "milestones", title: t("milestones.title"), icon: <Flag />, hint: latestMilestone(linkedMilestones.map((one) => one.name)), onSelect: milestones.action.onSelect },
        ]}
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
        <Parts
          parts={[
            {
              key: "content",
              title: t("item.content"),
              content: (
                <>
                  {summary && (
                    <Section title={summary.title}>
                      {textPart(summary.title, summary.text).content}
                    </Section>
                  )}
                  <TextParts
                    parts={[
                      ...texts.map((one) => textPart(one.title, one.text)),
                      !!(item.originRef || item.originQuote) && {
                        title: t("task.origin"),
                        content: (
                          <>
                            {item.originRef && (
                              <p>
                                <Evidence address={item.originRef} />
                              </p>
                            )}
                            {item.originQuote && (
                              <LongText key={item.originQuote}>
                                <blockquote className="max-w-[80ch] border-l-2 pl-4 whitespace-pre-wrap text-muted">{item.originQuote}</blockquote>
                              </LongText>
                            )}
                          </>
                        ),
                      },
                    ]}
                  />
                </>
              ),
            },
            ...parts,
            item.deliverables.length > 0 && { key: "deliverables", title: t("deliverables.title"), count: item.deliverables.length, content: <Deliverables items={item.deliverables} /> },
            linked > 0 && { key: "links", title: t("item.links"), count: linked, content: <RecordLinks groups={links} /> },
            { key: "changes", title: t("item.changes"), content: <RecentChanges changes={changes} entity={kind} id={item.id} projectId={item.projectId} /> },
          ]}
        />
      </Detail>
      {status.dialog}
      {milestones.dialog}
    </Page>
  );
}
