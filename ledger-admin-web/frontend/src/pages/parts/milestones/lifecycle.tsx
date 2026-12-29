// SPDX-License-Identifier: AGPL-3.0-or-later
// Closing, archiving and activating milestones, with the question before it.
import { router } from "@inertiajs/react";
import { type ReactNode, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { type Readiness, testsText, workText } from "./model";

export type Target = "CLOSED" | "ARCHIVED" | "ACTIVE";

interface Question {
  target: Target;
  milestones: Readiness[];
  single: boolean;
  /** Selected ones that have the status already. */
  skipped: number;
}

interface Options {
  /** The form of one milestone. */
  action: string;
  /** What every form sends along. */
  fields: Record<string, string>;
  onSaved?: () => void;
}

const GROUPS = ["BLOCKED", "READY_TO_CLOSE", "EMPTY"];

function Left({ m }: { m: Readiness }) {
  const lines = [workText(m), testsText(m)].filter(Boolean);
  return (
    <>
      {m.remaining > 0 ? <p>{t("milestones.confirm.left", m.remaining)}</p> : m.readinessState === "EMPTY" && <p>{t("milestones.confirm.empty")}</p>}
      {lines.length > 0 && (
        <ul className="list-disc pl-5">
          {lines.map((line) => (
            <li key={line}>{line}</li>
          ))}
        </ul>
      )}
    </>
  );
}

function Groups({ milestones }: { milestones: Readiness[] }) {
  return GROUPS.map((state) => {
    const members = milestones.filter((m) => m.readinessState === state);
    if (members.length === 0) return null;
    return (
      <section key={state} className="space-y-1">
        <h3 className="font-medium">{t(`milestones.confirm.group.${state}`, members.length)}</h3>
        <ul className="list-disc pl-5">
          {members.map((m) => (
            <li key={m.id}>
              {m.remaining > 0 ? t("milestones.confirm.stays", m.name, m.remaining) : state === "EMPTY" ? t("milestones.confirm.nothing", m.name) : m.name}
            </li>
          ))}
        </ul>
      </section>
    );
  });
}

export function useLifecycle({ action, fields, onSaved }: Options): {
  changeOne: (target: Target, milestone: Readiness) => void;
  changeMany: (target: Target, selected: Readiness[]) => void;
  asking: boolean;
  dialog: ReactNode;
} {
  const [question, setQuestion] = useState<Question | null>(null);
  const [busy, setBusy] = useState(false);
  const send = ({ target, milestones, single }: Omit<Question, "skipped">) => {
    const first = milestones[0];
    if (!first) return;
    const sent = single
      ? { ...fields, milestoneId: first.id, version: String(first.version), status: target }
      : { ...fields, status: target, milestoneIds: milestones.map((m) => m.id), versions: milestones.map((m) => String(m.version)) };
    router.post(single ? action : "/milestones/status/bulk", sent, {
      preserveScroll: true,
      preserveState: true,
      onStart: () => setBusy(true),
      onSuccess: (next) => {
        if (!next.props.formErrorDetail) onSaved?.();
      },
      onFinish: () => {
        setBusy(false);
        setQuestion(null);
      },
    });
  };
  // one milestone changes at once when nothing is left behind
  const changeOne = (target: Target, m: Readiness) => {
    const one = { target, milestones: [m], single: true };
    if (target === "ACTIVE" || (m.readinessState === "READY_TO_CLOSE" && m.closedUnverified === 0)) send(one);
    else setQuestion({ ...one, skipped: 0 });
  };
  const changeMany = (target: Target, selected: Readiness[]) => {
    const changing = selected.filter((m) => m.status !== target);
    setQuestion({ target, milestones: changing, single: false, skipped: selected.length - changing.length });
  };

  let dialog: ReactNode = null;
  if (question) {
    const { target, milestones, single, skipped } = question;
    const changes = target !== "ACTIVE";
    const refused = changes && milestones.some((m) => m.readinessState === "BLOCKED");
    const unverified = changes ? milestones.reduce((sum, m) => sum + m.closedUnverified, 0) : 0;
    const first = milestones[0];
    const title = single
      ? t(`milestones.confirm.${refused ? "refusedTitle" : "title"}.${target}`, first?.name)
      : t(`milestones.confirm.${refused ? "refusedTitles" : "titles"}.${target}`, milestones.length);
    const note = refused ? t(`milestones.confirm.rule.${target}`) : [!single && t("milestones.confirm.notes"), changes && t(`milestones.confirm.note.${target}`)].filter(Boolean).join(" ");
    dialog = (
      <Dialog open onClose={() => !busy && setQuestion(null)} title={title}>
        <div className="space-y-4">
          {single ? first && <Left m={first} /> : <Groups milestones={milestones} />}
          {!refused && unverified > 0 && <p>{t("milestones.confirm.unverified", unverified)}</p>}
          {skipped > 0 && <p>{t("milestones.confirm.skipped", skipped)}</p>}
          {note && <p className="text-sm text-muted">{note}</p>}
          <div className="flex flex-wrap justify-end gap-2">
            <Button onClick={() => setQuestion(null)} disabled={busy}>{t("common.cancel")}</Button>
            {!refused && (
              <Button look="primary" disabled={busy} aria-busy={busy} onClick={() => send(question)}>
                {single ? t(`milestones.confirm.submit.${target}`) : t(`milestones.confirm.submits.${target}`, milestones.length)}
              </Button>
            )}
          </div>
        </div>
      </Dialog>
    );
  }
  return { changeOne, changeMany, asking: question !== null, dialog };
}
