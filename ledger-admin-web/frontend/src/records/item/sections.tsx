// SPDX-License-Identifier: AGPL-3.0-or-later
// The parts of the pages of one issue, specification, task and decision record.
import type { ReactNode } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Section } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { CopyText, Evidence, Markdown, None, TextLink, Time } from "@/ui/text";
import { AttachedFiles } from "../files";
import type { AttachedFile, Change, Deliverable, ItemKind, ItemPage, VerificationState } from "./types";

/** The session that did something: its name, the id as help. An id without a name is cut at one line. */
export function Who({ id, at, className = "max-w-full" }: { id: string | null | undefined; at?: string | number | null; className?: string }) {
  const names = useNames();
  if (!id) return <None />;
  return (
    <span title={id} className={cx("inline-block truncate align-bottom", className)}>
      {names.session(id, at)}
    </span>
  );
}

/** The files of a record inside its card: a list set off by a line, not a box in a box. */
export const CardFiles = ({ attachmentId, files }: { attachmentId: string | null; files: AttachedFile[] | undefined }) => (
  <div className="empty:hidden [&>ul]:rounded-none [&>ul]:border-x-0 [&>ul]:border-b-0">
    <AttachedFiles attachmentId={attachmentId} files={files} />
  </div>
);

/** A named text of the record. */
export const TextSection = ({ title, text }: { title: string; text: string | null | undefined }) => (
  <Section title={title}>
    <Markdown text={text} />
  </Section>
);

/** The number of a record as a link to its page, with its title or its state behind it. */
export const RecordLink = ({ entity, id, children }: { entity: string; id: string; children?: ReactNode }) => {
  const page = recordHref(entity, id);
  return (
    <span className="inline-flex flex-wrap items-center gap-x-2.5">
      {page ? (
        <TextLink href={page} className="font-mono text-[0.92em] whitespace-nowrap">
          {id}
        </TextLink>
      ) : (
        <span className="font-mono text-[0.92em]">{id}</span>
      )}
      {children}
    </span>
  );
};

export function DeliverableCard({ deliverable: d, title }: { deliverable: Deliverable; title?: ReactNode }) {
  const { attachedFiles } = useProps<Partial<ItemPage>>();
  const names = useNames();
  return (
    <article className="space-y-3 p-4">
      <header className="flex flex-wrap items-center gap-x-3 gap-y-1">
        {title}
        <span className="font-medium">{names.code("DELIVERABLE_KIND", d.kind)}</span>
        {d.checkResult && <Status state={d.checkResult}>{label("checkResult", d.checkResult)}</Status>}
        <span className="ml-auto text-sm text-muted">
          <Who id={d.by} at={d.at} className="max-w-48" /> · <Time at={d.at} />
        </span>
      </header>
      {d.summary && <Markdown text={d.summary} />}
      <dl className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-x-4 gap-y-1 text-sm">
        <dt className="text-muted">{t("deliverables.ref")}</dt>
        <dd>
          <CopyText text={d.deliverableRef} />
        </dd>
        {d.location && (
          <>
            <dt className="text-muted">{t("deliverables.location")}</dt>
            <dd>
              <Evidence address={d.location} />
            </dd>
          </>
        )}
        {d.checkRef && (
          <>
            <dt className="text-muted">{t("deliverables.check")}</dt>
            <dd>
              <Evidence address={d.checkRef} />
            </dd>
          </>
        )}
      </dl>
      <CardFiles attachmentId={d.attachmentId} files={d.attachmentId ? attachedFiles?.[d.attachmentId] : undefined} />
    </article>
  );
}

export function Deliverables({ items }: { items: Deliverable[] }) {
  if (items.length === 0) return null;
  return (
    <Section title={t("deliverables.title")} count={items.length}>
      <div className="divide-y rounded-lg border bg-surface">
        {items.map((item) => (
          <DeliverableCard
            key={item.id}
            deliverable={item}
            title={
              <TextLink href={`/deliverables/${item.id}`} className="inline-flex min-h-6 min-w-6 items-center justify-center font-mono text-sm touch:min-w-11">
                #{item.id}
              </TextLink>
            }
          />
        ))}
      </div>
    </Section>
  );
}

/** What happened to the record, the newest first. */
export function RecentChanges({ changes, entity, id, projectId }: { changes: Change[]; entity: ItemKind; id: string; projectId: string }) {
  return (
    <Section title={t("item.recent")} actions={<ButtonLink href={href("/history", { project: projectId, entity, entityId: id })}>{t("item.fullHistory")}</ButtonLink>}>
      {changes.length === 0 ? (
        <p className="text-muted">{t("item.noChanges")}</p>
      ) : (
        <ol className="space-y-4 border-l pl-5">
          {changes.map((change) => (
            <li key={change.id} className="relative before:absolute before:top-2 before:-left-[25px] before:size-2 before:rounded-full before:bg-control">
              <p className="flex flex-wrap gap-x-2">
                <span className="font-medium">{label("historyOp", change.op)}</span>
                <span className="text-muted">
                  <Who id={change.author} at={change.id} className="max-w-48" /> · <Time at={change.at} />
                </span>
              </p>
              {change.reason && <p className="max-w-[80ch] whitespace-pre-line">{change.reason}</p>}
            </li>
          ))}
        </ol>
      )}
    </Section>
  );
}

const WaivedNotice = ({ title, waiver }: { title: string; waiver: { reason: string; waivedAt: string } }) => (
  <Notice
    tone="warn"
    title={
      <>
        {title} · <Time at={waiver.waivedAt} />
      </>
    }
  >
    <p className="whitespace-pre-line">{waiver.reason}</p>
  </Notice>
);

export function Verification({ state, id }: { state: VerificationState; id: string }) {
  const earlier = state.recent.filter((one) => one.id !== state.latest?.id).slice(0, 3);
  return (
    <Section
      id="verification"
      title={t("verificationCard.title")}
      actions={state.total > 0 && <ButtonLink href={href("/verifications", { target: id })}>{t("verificationCard.all")}</ButtonLink>}
    >
      {state.latest ? (
        <ul className="divide-y rounded-lg border bg-surface">
          {[state.latest, ...earlier].map((one) => (
            <li key={one.id} className="flex flex-wrap items-center gap-x-4 gap-y-1 px-4 py-3">
              <RecordLink entity="verification" id={one.id} />
              <Status state={one.retracted ? "neutral" : one.result}>{one.retracted ? t("verification.retracted") : label("verificationResult", one.result)}</Status>
              <span className="text-muted">{t("verifications.checks.summary", one.passed, one.items)}</span>
              <span className="ml-auto text-sm text-muted">
                <Who id={one.performedBy} at={one.recordedAt} className="max-w-48" /> · <Time at={one.recordedAt} />
              </span>
            </li>
          ))}
        </ul>
      ) : (
        <p className="text-muted">{t("verificationCard.none")}</p>
      )}
      {state.status === "STALE_AFTER_RETURN" && <Notice tone="warn">{t("verificationCard.stale")}</Notice>}
      {state.waivers.map((waiver) => (
        <WaivedNotice key={waiver.waivedAt} title={t("verificationCard.waived")} waiver={waiver} />
      ))}
    </Section>
  );
}

export { WaivedNotice };
