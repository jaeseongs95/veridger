// SPDX-License-Identifier: AGPL-3.0-or-later
// The parts of the pages of one issue, specification, task and decision record.
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Section } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { TextBox } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Notice, Status } from "@/ui/status";
import { Code, CopyButton, CopyText, Evidence, None, TextLink, Time } from "@/ui/text";
import { useFileButtons } from "../file-buttons";
import { AttachedFiles } from "../files";
import type { AttachedFile, Change, Deliverable, ItemKind, ItemPage, VerificationState } from "./types";

/** The session that did something: its name, the id as help. An id without a name is long and takes more lines. */
export function Who({
  id,
  at,
  className = "max-w-full",
}: {
  id: string | null | undefined;
  at?: string | number | null;
  className?: string;
}) {
  const names = useNames();
  if (!id) return <None />;
  return (
    <span title={id} className={cx("inline-block align-bottom whitespace-normal break-words", className)}>
      {names.session(id, at)}
    </span>
  );
}

/** A session among the properties of a record: its name, and its whole id to copy. */
export const Author = ({ id, at }: { id: string | null | undefined; at?: string | number | null }) => (
  <span className="inline-flex max-w-full items-center gap-1">
    <Who id={id} at={at} />
    {id && <CopyButton text={id} />}
  </span>
);

/** The files of a record inside its card: a list set off by a line, not a box in a box. */
export const CardFiles = ({ attachmentId, files }: { attachmentId: string | null; files: AttachedFile[] | undefined }) => (
  <div className="empty:hidden [&>ul]:rounded-none [&>ul]:border-x-0 [&>ul]:border-b-0">
    <AttachedFiles attachmentId={attachmentId} files={files} />
  </div>
);

/** A named text of the record, where a page shows several together. */
export const TextSection = ({ title, text }: { title: string; text: string | null | undefined }) => (
  <Section title={title}>
    <Markdown text={text} />
  </Section>
);

/** A named long text of the record, for `TextParts`: it has a tab to itself and is read in a box of most of the screen. */
export const textPart = (title: string, text: string | null | undefined) => ({
  title,
  content: (
    <TextBox label={title}>
      <Markdown text={text} />
    </TextBox>
  ),
});

/** The long texts of a record, one at a time: under each other they made the page several screens long. */
export function TextParts({ parts: given }: { parts: ({ title: string; content: ReactNode } | false)[] }) {
  const parts = given.filter((part) => !!part);
  return (
    <Parts
      inside
      parts={parts.map(({ title, content }) => ({
        key: title,
        title,
        content: (
          // with several, the tab above already shows the name
          <Section title={title} quiet={parts.length > 1}>
            {content}
          </Section>
        ),
      }))}
    />
  );
}

/** The number of a record as a link to its page, with its title or its state behind it. */
export const RecordLink = ({ entity, id, children, inText }: { entity: string; id: string; children?: ReactNode; inText?: boolean }) => {
  const page = recordHref(entity, id);
  return (
    <span className="inline-flex flex-wrap items-center gap-x-2.5">
      {page ? (
        <TextLink href={page} className="font-mono text-[0.92em] whitespace-nowrap" inText={inText}>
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
    <article className="space-y-3">
      <header className="flex flex-wrap items-center gap-x-3 gap-y-1">
        {title}
        <span className="font-medium">{names.code("DELIVERABLE_KIND", d.kind)}</span>
        {d.checkResult && <Status state={d.checkResult}>{label("checkResult", d.checkResult)}</Status>}
        <span className="ml-auto text-sm text-muted">
          <Who id={d.by} at={d.at} className="max-w-48" /> · <Time at={d.at} />
        </span>
      </header>
      {d.summary && <Markdown text={d.summary} />}
      <dl className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-x-4 gap-y-2 text-sm">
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

/** The deliverables of a record, the newest first; one opens in a popup. */
export function Deliverables({ items }: { items: Deliverable[] }) {
  const { Records, sheet, device } = useKit();
  // an upright tablet has no room for a column of its own for who recorded it, so the name stands under the time
  const stacked = device === "tablet";
  const names = useNames();
  const files = useFileButtons<Deliverable>((one) => `#${one.id}`);
  const [open, setOpen] = useState<Deliverable | null>(null);
  const kind = (one: Deliverable) => names.code("DELIVERABLE_KIND", one.kind);
  const check = (one: Deliverable) =>
    one.checkResult ? <Status state={one.checkResult}>{label("checkResult", one.checkResult)}</Status> : <None />;
  const title = (one: Deliverable) => one.summary || one.deliverableRef;
  return (
    <>
      <Records
        name="item-deliverables"
        label={t("deliverables.title")}
        // the server gives them in the order they were recorded
        rows={items.toReversed()}
        rowKey={(one) => one.id}
        onOpen={setOpen}
        columns={[
          { key: "summary", header: t("deliverables.summary"), main: true, cell: title },
          { key: "id", header: t("col.no"), cell: (one) => <Code className="text-muted">#{one.id}</Code> },
          { key: "kind", header: t("deliverables.kind"), cell: kind },
          { key: "check", header: t("deliverables.check"), cell: check },
          files.column,
          {
            key: "by",
            header: t("deliverables.by"),
            hidden: stacked,
            desktopOnly: true,
            cell: (one) => <Who id={one.by} at={one.at} className="max-w-40" />,
          },
          {
            key: "at",
            header: t("deliverables.recordedAt"),
            essential: true,
            cell: (one) => (
              <>
                <Time at={one.at} className="text-muted" />
                {stacked && <Who id={one.by} at={one.at} className="block max-w-28 text-xs text-muted" />}
              </>
            ),
          },
        ]}
        item={(one) => ({
          title: title(one),
          subtitle: `#${one.id}`,
          status: check(one),
          facts: [kind(one), <Time key="at" at={one.at} />],
        })}
        actions={sheet ? files.actions : undefined}
        empty={null}
      />
      <Dialog open={open !== null} onClose={() => setOpen(null)} title={t("deliverables.one", open?.id)} wide>
        {open && (
          <div className="space-y-4">
            <DeliverableCard deliverable={open} />
            <DialogFooter>
              <ButtonLink href={`/deliverables/${open.id}`}>{t("ui.openPage")}</ButtonLink>
            </DialogFooter>
          </div>
        )}
      </Dialog>
    </>
  );
}

/** What happened to the record, the newest first. */
export function RecentChanges({ changes, entity, id, projectId }: { changes: Change[]; entity: ItemKind; id: string; projectId: string }) {
  const { changeTotal = 0 } = useProps<{ changeTotal?: number }>();
  return (
    <Section
      quiet
      title={t("item.recent")}
      actions={<ButtonLink href={href("/history", { project: projectId, entity, entityId: id })}>{t("item.fullHistory")}</ButtonLink>}
    >
      {changeTotal > changes.length && <p className="text-sm text-muted">{t("verificationCard.recentOf", changes.length, changeTotal)}</p>}
      {changes.length === 0 ? (
        <p className="text-muted">{t("item.noChanges")}</p>
      ) : (
        <ol className="space-y-4 border-l pl-5">
          {changes.map((change) => (
            <li
              key={change.id}
              className="relative before:absolute before:top-2 before:-left-[25px] before:size-2 before:rounded-full before:bg-control"
            >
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
  const shown = state.latest ? earlier.length + 1 : 0;
  return (
    <Section
      id="verification"
      title={t("verificationCard.title")}
      quiet
      actions={state.total > 0 && <ButtonLink href={href("/verifications", { target: id })}>{t("verificationCard.all")}</ButtonLink>}
    >
      {shown > 0 && state.total > shown && <p className="text-sm text-muted">{t("verificationCard.recentOf", shown, state.total)}</p>}
      {state.latest ? (
        <ul className="divide-y rounded-lg border bg-surface">
          {[state.latest, ...earlier].map((one) => (
            <li key={one.id} className="flex flex-wrap items-center gap-x-4 gap-y-1 px-4 py-3">
              <RecordLink entity="verification" id={one.id} />
              <Status state={one.retracted ? "neutral" : one.result}>
                {one.retracted ? t("verification.retracted") : label("verificationResult", one.result)}
              </Status>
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
