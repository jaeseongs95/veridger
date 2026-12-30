// SPDX-License-Identifier: AGPL-3.0-or-later
import { History } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useApp, useProps } from "@/lib/app";
import { firstLine } from "@/lib/format";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { type FileFacts, FileGrid } from "@/records/files";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Facts, Section } from "@/ui/layout";
import { Names } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { useScrollStop } from "@/ui/scrolls";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, CopyButton, None, TextLink, Time } from "@/ui/text";
import { attachmentBase } from "../parts/records/attachment";
import { RetractDialog } from "../parts/records/retract-dialog";
import { type Item, Items, LastResults, Method, type RuleCheck, RuleChecks, Targets, type TargetView } from "../parts/records/verification-sections";

interface Summary {
  id: string;
  result: string;
  recordedAt: string;
  performedBy: string;
  retracted: boolean;
}

interface Props extends Refusal {
  verificationDetail: {
    id: string;
    projectId: string;
    result: string;
    methodSummary: string;
    environment: string | null;
    performedAt: string;
    recordedAt: string;
    performedBy: string;
    targets: TargetView[];
    items: Item[];
    attachmentIds: string[];
    retraction: { reason: string; retractedBy: string; retractedAt: string } | null;
    historyId: number | null;
    ruleChecks: RuleCheck[];
  };
  projectName: string | null;
  attachedFiles: Record<string, FileFacts[]>;
  /** When the files of each attachment were recorded. */
  attachedAt?: Record<string, string>;
  /** The newest records that share a target, at most as many as the server lists. */
  sameTarget: Summary[];
  /** How many share a target in all. */
  sameTargetTotal?: number;
  /** The method of each listed record, by its id. */
  sameTargetMethods?: Record<string, string>;
  retractOperationKey: string;
  retractFailed?: boolean;
  retractReason?: string | null;
  backHref: string;
}


/** The environment of a run can be many machines long: a long one shows its first lines, and all of it on request. */
function Environment({ text }: { text: string }) {
  const [open, setOpen] = useState(false);
  const long = text.length > 160 || text.split("\n").length > 4;
  const { ref, tabIndex } = useScrollStop<HTMLFieldSetElement>();
  return (
    <div className="space-y-1">
      {/* all of it is read in a box of its own, so that the buttons below stay on the screen */}
      <fieldset ref={ref} aria-label={t("verification.environment")} tabIndex={tabIndex} className={cx("min-w-0", open && "max-h-[40dvh] overflow-y-auto")}>
        <p className={cx("break-words whitespace-pre-wrap", long && !open && "line-clamp-4")}>{text}</p>
      </fieldset>
      {long && (
        <div className="flex items-center gap-2">
          <Button look="ghost" aria-expanded={open} className="-ml-3" onClick={() => setOpen(!open)}>
            {t(open ? "ui.showLess" : "ui.showAll")}
          </Button>
          <CopyButton text={text} label={t("verification.environment.copy")} />
        </div>
      )}
    </div>
  );
}

export default function VerificationPage() {
  const props = useProps<Props>();
  const { verificationDetail: v, attachedFiles, attachedAt = {}, sameTarget, sameTargetMethods = {} } = props;
  const sameTotal = props.sameTargetTotal ?? sameTarget.length;
  const { Page, Detail, Records } = useKit();
  const { attachments } = useApp();
  const names = useNames();
  const [retracting, setRetracting] = useState(props.retractFailed === true);
  const evidence = v.attachmentIds.flatMap((id) => (attachedFiles[id] ?? []).map((file) => ({ ...file, attachmentId: id })));
  // an attachment whose files the server cannot give is counted, not listed
  const lost = v.attachmentIds.filter((id) => !attachedFiles[id]?.length).length;
  const results = v.targets.reduce((sum, target) => sum + target.lastResults.length, 0);
  const result = (value: string, retracted: boolean) => (
    <span className="inline-flex gap-2">
      <Status state={value}>{label("verificationResult", value)}</Status>
      {retracted && <Status state="RETRACTED">{t("verification.retracted")}</Status>}
    </span>
  );
  const fullHistory = v.historyId !== null && { label: t("verification.history"), icon: <History />, href: href("/history", { project: v.projectId, entity: "verification", entityId: v.id }) };
  const current = (one: Summary) => one.id === v.id && <span className="text-sm text-muted">({t("verification.current")})</span>;
  const method = (one: Summary) => firstLine(sameTargetMethods[one.id] ?? "");
  return (
    <Page
      title={v.targets[0]?.title ?? t("verification.title", v.id)}
      subtitle={v.id}
      back={{ href: props.backHref, label: t("nav.verifications") }}
      badges={
        <>
          <Badge state={v.result}>{label("verificationResult", v.result)}</Badge>
          {v.retraction && <Badge state="RETRACTED">{t("verification.retracted")}</Badge>}
        </>
      }
      // the page has no one thing to do: the history leads elsewhere and the retraction asks for its reason before it happens
      actions={[
        fullHistory,
        !v.retraction && { label: t("verification.retract"), danger: true, onSelect: () => setRetracting(true) },
      ]}
    >
      {v.retraction && props.retractFailed && props.formErrorDetail && (
        <Notice tone="bad" alert>
          {props.formErrorDetail}
        </Notice>
      )}
      {v.retraction && (
        <Notice
          tone="warn"
          title={
            <>
              {t("verification.retractedNotice", names.session(v.retraction.retractedBy, v.retraction.retractedAt))} · <Time at={v.retraction.retractedAt} />
            </>
          }
        >
          <p className="whitespace-pre-wrap">{v.retraction.reason}</p>
        </Notice>
      )}
      <Detail
        aside={
          <>
            <Facts
              items={[
                [
                  t("common.project"),
                  <TextLink key="project" href={href("/verifications", { project: v.projectId })}>
                    {props.projectName ?? v.projectId}
                  </TextLink>,
                ],
                [t("verifications.actor"), names.session(v.performedBy, v.recordedAt)],
                [t("verification.performedAt"), <Time key="performed" at={v.performedAt} full />],
                [t("verifications.at"), <Time key="recorded" at={v.recordedAt} full />],
                v.environment !== null && [t("verification.environment"), <Environment key="environment" text={v.environment} />],
              ]}
            />
            <p className="text-sm text-muted">{t("verification.immutable")}</p>
          </>
        }
      >
        <Parts
          parts={[
            {
              key: "method",
              title: t("verification.method"),
              content: <Method text={v.methodSummary} />,
            },
            v.items.length > 0 && { key: "items", title: t("verification.items"), count: v.items.length, content: <Items items={v.items} /> },
            v.ruleChecks.length > 0 && { key: "rules", title: t("records.ruleChecks.title"), count: v.ruleChecks.length, content: <RuleChecks checks={v.ruleChecks} /> },
            v.targets.length > 0 && {
              key: "targets",
              title: t("verification.targets"),
              count: v.targets.length,
              content: (
                <Parts
                  inside
                  parts={[
                    { key: "records", title: t("verification.targets"), content: <Targets targets={v.targets} /> },
                    results > 0 && { key: "results", title: t("verification.lastResults"), count: results, content: <LastResults targets={v.targets} /> },
                  ]}
                />
              ),
            },
            {
              key: "evidence",
              title: t("verification.attachments"),
              count: evidence.length + lost,
              content: (
                <Section quiet title={t("verification.attachments")} count={evidence.length + lost}>
                  {v.attachmentIds.length === 0 && <p className="text-muted">{t("verification.noEvidence")}</p>}
                  {lost > 0 && <p className="text-sm text-muted">{t(attachments ? "verification.evidence.unavailable" : "history.attachment.notConfigured", lost)}</p>}
                  {evidence.length > 0 && (
                    <FileGrid
                      name="verification-evidence"
                      label={t("verification.attachments")}
                      rows={evidence}
                      base={(file) => attachmentBase(file.attachmentId)}
                      at={(file) => attachedAt[file.attachmentId]}
                    />
                  )}
                </Section>
              ),
            },
            sameTarget.length > 0 && {
              key: "history",
              title: t("verification.sameTarget"),
              count: sameTotal,
              content: (
                <Section quiet title={t("verification.sameTarget")} count={sameTotal}>
                  {sameTotal > sameTarget.length && (
                    // the list of verifications has the rest, narrowed to one target at a time
                    <div className="space-y-1 text-sm text-muted">
                      <p>{t("verification.sameTarget.recent", sameTarget.length, sameTotal)}</p>
                      <Names
                        items={v.targets.map((target) => (
                          <TextLink key={`${target.entity}${target.id}`} href={href("/verifications", { project: v.projectId, target: target.id, period: "all" })}>
                            {t("verification.sameTarget.all", target.id)}
                          </TextLink>
                        ))}
                      />
                    </div>
                  )}
                  <Records
                    name="verification-history"
                    label={t("verification.sameTarget")}
                    rows={sameTarget}
                    rowKey={(one) => one.id}
                    // the record of this page leads nowhere: it is already open
                    href={(one) => (one.id === v.id ? null : `/verifications/${encodeURIComponent(one.id)}`)}
                    columns={[
                      // the mark of this record stands beside its number: in the name the whole of which is cut to two lines, it fell off
                      {
                        key: "id",
                        header: t("col.id"),
                        cell: (one) => (
                          <>
                            <Code className="text-muted">{one.id}</Code> {current(one)}
                          </>
                        ),
                      },
                      {
                        key: "method",
                        header: t("verification.method"),
                        main: true,
                        cell: (one) => method(one) || <None />,
                      },
                      { key: "result", header: t("verifications.result"), essential: true, cell: (one) => result(one.result, one.retracted) },
                      { key: "at", header: t("verifications.at"), essential: true, cell: (one) => <Time at={one.recordedAt} full /> },
                      { key: "actor", header: t("verifications.actor"), desktopOnly: true, cell: (one) => <span className="block max-w-40 truncate">{names.session(one.performedBy, one.recordedAt)}</span> },
                    ]}
                    item={(one) => ({
                      title: method(one) || <Time at={one.recordedAt} full />,
                      subtitle: one.id,
                      status: result(one.result, one.retracted),
                      facts: [current(one) || null, names.session(one.performedBy, one.recordedAt), method(one) ? <Time key="at" at={one.recordedAt} /> : null],
                    })}
                    empty={<None />}
                  />
                </Section>
              ),
            },
          ]}
        />
      </Detail>
      {!v.retraction && <RetractDialog open={retracting} onClose={() => setRetracting(false)} id={v.id} operationKey={props.retractOperationKey} reason={props.retractReason ?? ""} />}
    </Page>
  );
}
