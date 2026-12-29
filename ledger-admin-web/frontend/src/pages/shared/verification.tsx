// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Refusal } from "@/lib/types";
import { AttachedFiles } from "@/records/files";
import type { AttachedFile } from "@/records/item/types";
import { Facts, Section } from "@/ui/layout";
import { Badge, Notice, Status } from "@/ui/status";
import { TextLink, Time } from "@/ui/text";
import { RetractDialog } from "../parts/records/retract-dialog";
import { type Item, Items, LastResults, Method, type RuleCheck, RuleChecks, Targets, type TargetView } from "../parts/records/verification-sections";

interface Summary {
  id: string;
  result: string;
  recordedAt: string;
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
  attachedFiles: Record<string, AttachedFile[]>;
  sameTarget: Summary[];
  retractOperationKey: string;
  retractFailed?: boolean;
  retractReason?: string | null;
  backHref: string;
}

export default function VerificationPage() {
  const props = useProps<Props>();
  const { verificationDetail: v, attachedFiles, sameTarget } = props;
  const { Page, Detail } = useKit();
  const names = useNames();
  const [retracting, setRetracting] = useState(props.retractFailed === true);
  const result = (value: string, retracted: boolean) => (
    <span className="inline-flex gap-2">
      <Status state={value}>{label("verificationResult", value)}</Status>
      {retracted && <Status state="RETRACTED">{t("verification.retracted")}</Status>}
    </span>
  );
  return (
    <Page
      title={t("verification.title", v.id)}
      subtitle={v.id}
      back={{ href: props.backHref, label: t("nav.verifications") }}
      badges={
        <>
          <Badge state={v.result}>{label("verificationResult", v.result)}</Badge>
          {v.retraction && <Badge state="RETRACTED">{t("verification.retracted")}</Badge>}
        </>
      }
      actions={[
        v.historyId !== null && { label: t("verification.history"), href: href("/history", { project: v.projectId, entity: "verification", entityId: v.id }) },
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
                v.environment !== null && [t("verification.environment"), <span key="env" className="break-words whitespace-pre-wrap">{v.environment}</span>],
              ]}
            />
            <p className="text-sm text-muted">{t("verification.immutable")}</p>
          </>
        }
      >
        <Method text={v.methodSummary} />
        <Targets targets={v.targets} />
        <Items items={v.items} />
        <RuleChecks checks={v.ruleChecks} />
        <Section title={t("verification.attachments")} count={v.attachmentIds.length}>
          {v.attachmentIds.length === 0 ? (
            <p className="text-muted">{t("verification.noEvidence")}</p>
          ) : (
            v.attachmentIds.map((id) => <AttachedFiles key={id} attachmentId={id} files={attachedFiles[id]} />)
          )}
        </Section>
        <LastResults targets={v.targets} />
        {sameTarget.length > 0 && (
          <Section title={t("verification.sameTarget")} count={sameTarget.length}>
            <ol className="divide-y rounded-lg border bg-surface">
              {sameTarget.map((one) => (
                <li key={one.id} aria-current={one.id === v.id || undefined} className="flex flex-wrap items-center gap-x-4 gap-y-1 px-4 py-3">
                  <TextLink href={`/verifications/${encodeURIComponent(one.id)}`}>
                    <Time at={one.recordedAt} full />
                  </TextLink>
                  {result(one.result, one.retracted)}
                  {one.id === v.id && <span className="text-sm text-muted">({t("verification.current")})</span>}
                </li>
              ))}
            </ol>
          </Section>
        )}
      </Detail>
      {!v.retraction && <RetractDialog open={retracting} onClose={() => setRetracting(false)} id={v.id} operationKey={props.retractOperationKey} reason={props.retractReason ?? ""} />}
    </Page>
  );
}
