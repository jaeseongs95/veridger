// SPDX-License-Identifier: AGPL-3.0-or-later
// What one row of the history changed, field by field.
import { t } from "@/lib/i18n";
import { label, stateLabel, useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Facts } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Evidence, None, TextLink, Time } from "@/ui/text";

export interface HistoryRow {
  id: number;
  at: string;
  authorId: string;
  entity: string;
  entityId: string;
  op: string;
  fromState: string | null;
  toState: string | null;
  changes: { text: string } | null;
  beforeData: { text: string } | null;
  reason: string | null;
  evidenceUri: string | null;
  attachmentId: string | null;
  ownerKey: string | null;
}

/**
 * The record a row is about. The key of a deliverable row is `<kind>:<id>@<deliverable>` (older ones `<issue>@<deliverable>`),
 * so it is read back into the record that the deliverable belongs to; a key that could be read two ways stays as it is.
 */
export function historyTarget(row: HistoryRow): { deliverable: boolean; entity: string; id: string } {
  const asWritten = { deliverable: false, entity: row.entity, id: row.entityId };
  if (row.entity !== "deliverable") return asWritten;
  const prefixed = /^(issue|spec|task):(.+)$/s.exec(row.entityId);
  const entity = prefixed?.[1] ?? "issue";
  const parts = (prefixed?.[2] ?? row.entityId).split("@");
  if (!row.ownerKey && entity !== "issue" && parts.length > 2) return asWritten;
  const id = row.ownerKey ?? parts[0]!;
  return prefixed || parts.length > 1 ? { deliverable: true, entity, id } : asWritten;
}

/** The number of an entry, which leads to the record it is about. */
export function HistoryNumber({ row, itemHref }: { row: HistoryRow; itemHref: string | undefined }) {
  const target = historyTarget(row);
  const page = itemHref ?? recordHref(target.entity, target.id);
  const number = `#${row.id}`;
  return page ? (
    <TextLink href={page} className="inline-block min-w-6 font-mono text-[0.92em] touch:min-w-11">
      {number}
      <span className="sr-only"> {target.id}</span>
    </TextLink>
  ) : (
    <span className="font-mono text-muted">{number}</span>
  );
}

/** The fields of a JSON object, or null when the text is something else. */
function fieldsOf(document: { text: string } | null): [string, unknown][] | null {
  if (!document) return [];
  try {
    const value: unknown = JSON.parse(document.text);
    return value !== null && typeof value === "object" && !Array.isArray(value) ? Object.entries(value) : null;
  } catch (failure) {
    console.error("a document of the history could not be read as JSON", failure);
    return null;
  }
}

/** `short` leaves only the new state to see where a tablet held upright has no room; the old one is still read out. */
/** The change of a state; where a list is narrow, `short` leaves the new one. */
export function Transition({ row, short }: { row: HistoryRow; short?: boolean }) {
  if (!row.fromState && !row.toState) return null;
  const state = (value: string | null) => (value ? <Status state={value}>{stateLabel(row.entity, value)}</Status> : <None />);
  return (
    <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
      <span className={short && row.toState ? "inline-flex items-center gap-1.5 @max-[58rem]:sr-only" : "contents"}>
        {state(row.fromState)}
        <span aria-hidden="true">→</span>
      </span>
      {state(row.toState)}
    </span>
  );
}

function Value({ value }: { value: unknown }) {
  if (value === null || value === undefined || value === "") return <None />;
  return <span className="break-words whitespace-pre-wrap">{typeof value === "string" ? value : JSON.stringify(value, null, 2)}</span>;
}

/** A change is written as [before, after]; anything else is shown as it is. */
function ChangedFields({ fields }: { fields: [string, unknown][] }) {
  return (
    <dl className="divide-y rounded-md border">
      {fields.map(([name, change]) => (
        <div key={name} className="space-y-1 px-3 py-2">
          <dt className="font-mono text-xs text-muted">{name}</dt>
          {Array.isArray(change) && change.length === 2 ? (
            <dd className="grid gap-1">
              <span className="rounded-sm bg-bad-soft px-2 py-1">
                <span className="sr-only">{t("records.history.before")}: </span>
                <Value value={change[0]} />
              </span>
              <span className="rounded-sm bg-good-soft px-2 py-1">
                <span className="sr-only">{t("records.history.after")}: </span>
                <Value value={change[1]} />
              </span>
            </dd>
          ) : (
            <dd>
              <Value value={change} />
            </dd>
          )}
        </div>
      ))}
    </dl>
  );
}

function Recorded({ title, document }: { title: string; document: { text: string } | null }) {
  const fields = fieldsOf(document);
  return (
    <section aria-label={title} className="space-y-2">
      <h3 className="font-semibold">{title}</h3>
      {fields === null ? (
        <pre className="overflow-x-auto rounded-md bg-sunken p-3 font-mono text-xs">{document?.text}</pre>
      ) : (
        fields.length === 0 && <p className="text-muted">{t("history.changes.none")}</p>
      )}
      {fields && fields.length > 0 && <ChangedFields fields={fields} />}
    </section>
  );
}

export function HistoryDialog({ row, page, milestones, onClose }: { row: HistoryRow | null; page: string | undefined; milestones: string[]; onClose: () => void }) {
  const names = useNames();
  if (!row) return null;
  const target = historyTarget(row);
  const targetPage = page ?? recordHref(target.entity, target.id);
  return (
    <Dialog
      open
      side
      onClose={onClose}
      title={`#${row.id} ${label("historyOp", row.op)}`}
      description={
        <>
          {target.deliverable && `${label("entity", row.entity)} · `}
          {label("entity", target.entity)} {target.id} · {names.session(row.authorId, row.id)} · <Time at={row.at} full />
        </>
      }
    >
      <div className="space-y-5">
        <Transition row={row} />
        <Facts
          items={[
            [t("history.reason"), row.reason ? <span className="break-words whitespace-pre-wrap">{row.reason}</span> : <None />],
            [t("verifications.evidence"), <Evidence key="evidence" address={row.evidenceUri} />],
            milestones.length > 0 && [t("history.milestone.recorded"), milestones.join(", ")],
          ]}
        />
        <Recorded title={t("history.changes")} document={row.changes} />
        {row.beforeData && <Recorded title={t("records.history.beforeData")} document={row.beforeData} />}
        <div className="flex flex-wrap gap-2">
          {targetPage && <ButtonLink href={targetPage}>{t("deliverable.openTarget")}</ButtonLink>}
          {row.changes && <Button onClick={() => void navigator.clipboard.writeText(row.changes!.text)}>{t("history.changes.copyJson")}</Button>}
        </div>
      </div>
    </Dialog>
  );
}
