// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { AdrChain, type Chain, type ChainEntry } from "@/pages/parts/work/adr-chain";
import { NoStatusChange, StatusRefusal } from "@/pages/parts/work/status-closed";
import { RecordLinks } from "@/records/item/links";
import { RecordLink } from "@/records/item/references";
import { Author, RecentChanges, TextParts, textPart } from "@/records/item/sections";
import { useStatusChange } from "@/records/item/status";
import type { Change } from "@/records/item/types";
import { Facts, Section } from "@/ui/layout";
import { Names } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Notice } from "@/ui/status";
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

/** What the record is linked to, and its milestones under that. */
function Related({ adr }: { adr: Adr }) {
  return (
    <Section quiet title={t("adr.links")}>
      <RecordLinks
        groups={[...new Set(adr.links.map((link) => link.kind))].map((kind) => ({
          title: label("entity", kind),
          items: adr.links.filter((link) => link.kind === kind).map((link) => ({ entity: link.kind, id: link.id, title: link.title, state: link.state })),
        }))}
      />
      {adr.milestones.length > 0 && (
        <div className="space-y-2">
          <h3 className="text-sm text-muted">{t("adr.milestones")}</h3>
          <Names
            items={adr.milestones.map((milestone) => (
              <TextLink key={milestone.milestoneId} href={href("/milestones", { project: adr.projectId })}>
                {milestone.name}
              </TextLink>
            ))}
          />
        </div>
      )}
    </Section>
  );
}

export default function AdrPage() {
  const { adr, chainNear, chainFolded } = useProps<{ adr: Adr; chainNear: ChainEntry[]; chainFolded: boolean }>();
  const { Page, Detail } = useKit();
  const names = useNames();
  const status = useStatusChange();
  const { current } = adr.chain;
  const related = adr.links.length + adr.milestones.length;
  // a tab that could only say that there is nothing is not offered; the properties say it
  const chained = adr.chain.entries.length > 1 || adr.supersedes.length > 0;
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
                [t("common.owner"), <Author key="owner" id={adr.ownerActorId} />],
                [t("item.createdBy"), <Author key="createdBy" id={adr.createdBy} at={adr.createdAt} />],
                [t("col.updated"), <Time key="updated" at={adr.updatedAt} full />],
                !chained && [t("adr.chain"), t("adr.chainNone")],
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
              <TextLink inText href={`/adrs/${encodeURIComponent(adr.supersededBy)}`}>{t("adr.supersededView", adr.supersededBy)}</TextLink>
              {current !== null && current !== adr.supersededBy && (
                <span>
                  {t("adr.currentIs")} <RecordLink inText entity="adr" id={current} />
                </span>
              )}
            </p>
          </Notice>
        )}
        <Parts
          parts={[
            {
              key: "content",
              title: t("item.content"),
              content: <TextParts parts={PARTS.map((part) => textPart(label("adrPart", part), adr[part]))} />,
            },
            related > 0 && { key: "links", title: t("adr.links"), count: related, content: <Related adr={adr} /> },
            chained && { key: "chain", title: t("adr.chain"), content: <AdrChain chain={adr.chain} near={chainNear} folded={chainFolded} supersedes={adr.supersedes} /> },
            { key: "changes", title: t("item.changes"), content: <RecentChanges changes={adr.recentChanges} entity="adr" id={adr.id} projectId={adr.projectId} /> },
          ]}
        />
      </Detail>
      {status.dialog}
    </Page>
  );
}
