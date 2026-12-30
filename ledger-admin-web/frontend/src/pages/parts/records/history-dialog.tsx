// SPDX-License-Identifier: AGPL-3.0-or-later
// What one row of the history changed, field by field.
import { Check, Copy } from "lucide-react";
import { fullTime } from "@/lib/format";
import { hasText, t } from "@/lib/i18n";
import { label, stateLabel, useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Facts } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Evidence, None, TextLink, Time, useCopy } from "@/ui/text";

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

/** The change of a state. */
export function Transition({ row }: { row: HistoryRow }) {
  if (!row.fromState && !row.toState) return null;
  const state = (value: string | null) => (value ? <Status state={value}>{stateLabel(row.entity, value)}</Status> : <None />);
  return (
    <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
      {state(row.fromState)}
      <span aria-hidden="true">→</span>
      {state(row.toState)}
    </span>
  );
}

function Value({ value }: { value: unknown }) {
  if (value === null || value === undefined || value === "") return <None />;
  return <span className="break-words whitespace-pre-wrap">{textOf(value)}</span>;
}

/** The name of a field as the screen says it; a link change is named after the kind of the linked record. */
const fieldLabel = (name: string): string => (hasText(`history.field.${name}`) ? t(`history.field.${name}`) : label("entity", name));

/** A value of a field in the words of the screens: states, codes, people and times. What is free text stays as it is. */
function useWords(row: HistoryRow) {
  const names = useNames();
  const words = (name: string, value: unknown): unknown => {
    if (Array.isArray(value)) return value.map((one) => words(name, one));
    if (typeof value === "boolean") return t(value ? "common.yes" : "common.no");
    if (typeof value !== "string" || !value) return value;
    if (name === "status" || name === "state") return stateLabel(row.entity, value);
    if (name === "severity") return names.code("ISSUE_SEVERITY", value);
    if (name === "category") return names.code("ISSUE_CATEGORY", value);
    if (name === "kind" && row.entity === "deliverable") return names.code("DELIVERABLE_KIND", value);
    if (name === "check_result") return label("checkResult", value);
    if (name === "result" && row.entity === "verification") return label("verificationResult", value);
    if (name === "owner_actor_id" || name === "decided_by") return names.session(value, row.id);
    if (name.endsWith("_at") && !Number.isNaN(Date.parse(value))) return fullTime(value);
    return value;
  };
  return words;
}

/** A list of words reads on one line; anything else that is not a text stays as JSON. */
const textOf = (value: unknown): string =>
  typeof value === "string" ? value : Array.isArray(value) && value.every((one) => typeof one === "string" || typeof one === "number") ? value.join(", ") : JSON.stringify(value, null, 2);

/** A change is written as [before, after]; anything else is shown as it is. */
function ChangedFields({ row, fields }: { row: HistoryRow; fields: [string, unknown][] }) {
  const words = useWords(row);
  return (
    <dl className="divide-y rounded-md border">
      {fields.map(([name, change]) => (
        <div key={name} className="space-y-1 px-3 py-2">
          <dt className="text-sm font-medium">{fieldLabel(name)}</dt>
          {Array.isArray(change) && change.length === 2 ? (
            <dd className="grid gap-1">
              <span className="rounded-sm bg-bad-soft px-2 py-1">
                <span className="mr-2 text-xs text-muted">{t("records.history.before")}</span>
                <Value value={words(name, change[0])} />
              </span>
              <span className="rounded-sm bg-good-soft px-2 py-1">
                <span className="mr-2 text-xs text-muted">{t("records.history.after")}</span>
                <Value value={words(name, change[1])} />
              </span>
            </dd>
          ) : (
            <dd>
              <Value value={words(name, change)} />
            </dd>
          )}
        </div>
      ))}
    </dl>
  );
}

function Recorded({ row, title, document }: { row: HistoryRow; title: string; document: { text: string } | null }) {
  const all = fieldsOf(document);
  // the change of the state stands above, so the same field is not repeated here
  const fields = all && (row.fromState || row.toState) ? all.filter(([name, change]) => !((name === "status" || name === "state") && Array.isArray(change))) : all;
  // a part without a field says nothing, such as the changes of a creation
  if (fields && fields.length === 0) return null;
  return (
    <section aria-label={title} className="space-y-2">
      <h3 className="font-semibold">{title}</h3>
      {fields === null ? <pre className="overflow-x-auto rounded-md bg-sunken p-3 font-mono text-xs">{document?.text}</pre> : <ChangedFields row={row} fields={fields} />}
    </section>
  );
}

/** Copies the raw document of a change. It says what it copies: a sign alone beside another button told nobody. */
function CopyJson({ text }: { text: string }) {
  const { state, said, copy } = useCopy();
  return (
    <>
      <Button look="ghost" icon={state === "copied" ? <Check /> : <Copy />} onClick={() => copy(text)}>
        {t("history.changes.copyJson")}
      </Button>
      {/* a success shows by the sign of the button; a failure is said in words that are seen */}
      <output className={state === "failed" ? "self-center text-xs text-bad" : "sr-only"}>
        {said}
      </output>
    </>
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
            !!row.reason && [t("history.reason"), <span key="reason" className="break-words whitespace-pre-wrap">{row.reason}</span>],
            !!row.evidenceUri && [t("verifications.evidence"), <Evidence key="evidence" address={row.evidenceUri} />],
            milestones.length > 0 && [t("history.milestone.recorded"), milestones.join(", ")],
          ]}
        />
        <Recorded row={row} title={t("history.changes")} document={row.changes} />
        {row.beforeData && <Recorded row={row} title={t("records.history.beforeData")} document={row.beforeData} />}
        <DialogFooter>
          {/* the raw document is for few readers, so it is a quiet button beside the way to the record */}
          {row.changes && <CopyJson text={row.changes.text} />}
          {targetPage && <ButtonLink href={targetPage}>{t("deliverable.openTarget", target.id)}</ButtonLink>}
        </DialogFooter>
      </div>
    </Dialog>
  );
}
