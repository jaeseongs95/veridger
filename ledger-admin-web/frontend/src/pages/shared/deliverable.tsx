// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { firstLine } from "@/lib/format";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import type { Deliverable } from "@/records/item/types";
import { Card, Facts, Section } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { Names, useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Status } from "@/ui/status";
import { Code, CopyText, Evidence, TextLink, Time } from "@/ui/text";
import { AttachmentPanel, type Panel } from "../parts/records/attachment";
import { Target } from "../parts/records/targets";

interface EvidenceRun {
  runId: string;
  runNo: number;
  commit: string | null;
  publishedAt: string | null;
  results: { caseId: string; outcome: string }[];
}

interface Props {
  deliverableDetail: {
    target: string;
    targetId: string;
    projectId: string | null;
    targetTitle: string | null;
    deliverable: Deliverable;
    evidenceRuns: EvidenceRun[];
  };
  projectName: string | null;
  attachment: Panel | null;
  preview: boolean;
  backHref: string;
}

export default function DeliverablePage() {
  const { deliverableDetail: detail, projectName, attachment, preview, backHref } = useProps<Props>();
  const { Page } = useKit();
  const names = useNames();
  const runs = useFew(detail.evidenceRuns, 5);
  const d = detail.deliverable;
  const ran = detail.evidenceRuns.length > 0;
  const targetPage = detail.projectId ? recordHref(detail.target, detail.targetId) : null;
  const line = d.summary && firstLine(d.summary);
  return (
    <Page
      // what was recorded names the page; the number stands under it
      title={line || detail.targetTitle || t("deliverable.title", d.id)}
      subtitle={`#${d.id}`}
      back={{ href: backHref, label: t("nav.deliverables") }}
      badges={d.checkResult && <Badge state={d.checkResult}>{label("checkResult", d.checkResult)}</Badge>}
      primary={targetPage ? { label: t("deliverable.openTarget", detail.targetId), href: targetPage } : undefined}
    >
      <div className="space-y-5">
        {/* a few facts stand on the page itself rather than behind a button */}
        <Card>
          <Facts
            items={[
              // the button of the page leads to the target, so its number here is not a second link
              [t("deliverables.target"), <Target key="target" entity={detail.target} id={detail.targetId} page={null} />],
              detail.targetTitle !== null && [t("deliverable.targetTitle"), detail.targetTitle],
              detail.projectId !== null && [
                t("common.project"),
                <TextLink key="project" href={href("/deliverables", { project: detail.projectId })}>
                  {projectName ?? detail.projectId}
                </TextLink>,
              ],
              [t("deliverables.kind"), names.code("DELIVERABLE_KIND", d.kind)],
              [t("deliverables.ref"), <CopyText key="ref" text={d.deliverableRef} />],
              !!d.location && [t("deliverables.location"), <Evidence key="location" address={d.location} />],
              !!d.checkRef && [t("deliverables.check"), <Evidence key="check" address={d.checkRef} />],
              [t("deliverables.by"), names.session(d.by, d.at)],
              [t("deliverables.recordedAt"), <Time key="at" at={d.at} full />],
            ]}
          />
        </Card>
        {detail.projectId === null && <p className="text-muted">{t("deliverable.targetMissing")}</p>}
        {/* the name of the page is the first line of the summary; only what says more than that stands here */}
        {d.summary && d.summary.trim() !== line && (
          <Section title={t("deliverables.summary")}>
            <Card>
              <Markdown text={d.summary} />
            </Card>
          </Section>
        )}
        {/* without runs the file stands alone under its own name */}
        <Parts
          parts={[
            {
              key: "attachment",
              title: t("deliverable.attachment"),
              content: (
                <Section quiet={ran} title={t("deliverable.attachment")}>
                  {attachment ? <AttachmentPanel attachment={attachment} preview={preview} /> : <p className="text-muted">{t("deliverables.attachment.missing")}</p>}
                </Section>
              ),
            },
            ran && {
              key: "runs",
              title: t("deliverable.runs"),
              count: detail.evidenceRuns.length,
              content: (
                <Section quiet title={t("deliverable.runs")} count={detail.evidenceRuns.length}>
                  <ul className="divide-y rounded-lg border bg-surface">
                    {runs.shown.map((run) => (
                      <li key={run.runId} className="space-y-1 px-4 py-3">
                        <p className="flex flex-wrap items-center gap-x-3">
                          <TextLink href={`/tests/runs/${encodeURIComponent(run.runId)}`}>#{run.runNo}</TextLink>
                          {run.commit && <Code>{run.commit.slice(0, 12)}</Code>}
                          {run.publishedAt && <Time at={run.publishedAt} className="text-muted" />}
                        </p>
                        {run.results.length === 0 ? (
                          <p className="text-sm text-muted">{t("deliverable.runs.noCase")}</p>
                        ) : (
                          <Names
                            first={10}
                            items={run.results.map((result) => (
                              <span key={result.caseId} className="inline-flex items-center gap-2">
                                <TextLink href={`/tests/${encodeURIComponent(result.caseId)}`} className="font-mono text-sm">
                                  {result.caseId}
                                </TextLink>
                                <Status state={result.outcome}>{label("testOutcome", result.outcome)}</Status>
                              </span>
                            ))}
                          />
                        )}
                      </li>
                    ))}
                  </ul>
                  {runs.more}
                </Section>
              ),
            },
          ]}
        />
      </div>
    </Page>
  );
}
