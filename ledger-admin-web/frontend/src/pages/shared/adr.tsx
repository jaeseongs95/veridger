// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, stateLabel, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { AdrChain, type Chain, type ChainEntry } from "@/pages/parts/work/adr-chain";
import { NoStatusChange, StatusRefusal } from "@/pages/parts/work/status-closed";
import { RecentChanges, RecordLink, TextSection, Who } from "@/records/item/sections";
import { useStatusChange } from "@/records/item/status";
import type { Change } from "@/records/item/types";
import { Facts, Section } from "@/ui/layout";
import { Badge, Notice, Status } from "@/ui/status";
import { CopyText, TextLink, Time } from "@/ui/text";

const PARTS = ["context", "decision", "alternatives", "consequences"] as const;

interface Adr extends Record<(typeof PARTS)[number], string> {
  id: string;
  projectId: string;
  title: string;
  status: string;
  decidedAt: string | null;
  supersededBy: string | null;
  supersedes: string[];
  ownerActorId: string | null;
  version: number;
  createdAt: string;
  updatedAt: string;
  createdBy: string;
  links: { kind: string; id: string; title: string; state: string }[];
  milestones: { milestoneId: string; name: string }[];
  chain: Chain;
  recentChanges: Change[];
}

export default function AdrPage() {
  const { adr, chainNear, chainFolded } = useProps<{ adr: Adr; chainNear: ChainEntry[]; chainFolded: boolean }>();
  const { Page, Detail } = useKit();
  const names = useNames();
  const status = useStatusChange();
  const { current } = adr.chain;
  const related = adr.links.length + adr.milestones.length;
  return (
    <Page
      title={adr.title}
      subtitle={adr.id}
      back={{ href: href("/adrs", { project: adr.projectId }), label: t("adrs.title") }}
      badges={
        <>
          <Badge state={adr.status}>{label("adrStatus", adr.status)}</Badge>
          {adr.id === current && <Badge tone="good">{t("adr.chainCurrent")}</Badge>}
        </>
      }
      primary={status.action}
    >
      <Detail
        aside={
          <>
            <Facts
              items={[
                [t("col.id"), <CopyText key="id" text={adr.id} />],
                [t("common.project"), <TextLink key="project" href={href("/adrs", { project: adr.projectId })}>{names.project(adr.projectId)}</TextLink>],
                [t("adr.decidedAt"), adr.decidedAt ? <Time key="decided" at={adr.decidedAt} full /> : <span className="text-muted">{t("adr.notDecided")}</span>],
                [t("common.owner"), <Who key="owner" id={adr.ownerActorId} />],
                [t("item.createdBy"), <Who key="createdBy" id={adr.createdBy} at={adr.createdAt} />],
                [t("col.version"), adr.version],
                [t("col.updated"), <Time key="updated" at={adr.updatedAt} full />],
              ]}
            />
            <NoStatusChange />
            <p className="text-sm text-muted">{t("adr.readOnly.short")}</p>
          </>
        }
      >
        <StatusRefusal />
        {adr.supersededBy !== null && (
          <Notice tone="warn" title={t("adr.superseded", adr.supersededBy)}>
            <p className="flex flex-wrap gap-x-4 gap-y-1">
              <TextLink href={`/adrs/${encodeURIComponent(adr.supersededBy)}`}>{t("adr.supersededView", adr.supersededBy)}</TextLink>
              {current !== null && current !== adr.supersededBy && (
                <span>
                  {t("adr.currentIs")} <RecordLink entity="adr" id={current} />
                </span>
              )}
            </p>
          </Notice>
        )}
        {PARTS.map((part) => (
          <TextSection key={part} title={label("adrPart", part)} text={adr[part]} />
        ))}
        <AdrChain chain={adr.chain} near={chainNear} folded={chainFolded} supersedes={adr.supersedes} />
        {related > 0 && (
          <Section title={t("adr.links")} count={related}>
            <ul className="space-y-2">
              {adr.links.map((link) => (
                <li key={`${link.kind}${link.id}`} className="flex flex-wrap items-center gap-x-3 gap-y-1">
                  <span className="text-muted">{label("entity", link.kind)}</span>
                  <RecordLink entity={link.kind} id={link.id} />
                  <Status state={link.state}>{stateLabel(link.kind, link.state)}</Status>
                  <span>{link.title}</span>
                </li>
              ))}
              {adr.milestones.map((milestone) => (
                <li key={milestone.milestoneId} className="flex flex-wrap items-center gap-x-3">
                  <span className="text-muted">{t("adr.milestones")}</span>
                  <TextLink href={href("/milestones", { project: adr.projectId })}>{milestone.name}</TextLink>
                </li>
              ))}
            </ul>
          </Section>
        )}
        <RecentChanges changes={adr.recentChanges} entity="adr" id={adr.id} projectId={adr.projectId} />
      </Detail>
      {status.dialog}
    </Page>
  );
}
