// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { cx } from "./cx";

export type Tone = "neutral" | "info" | "good" | "warn" | "bad";

const DOT: Record<Tone, string> = { neutral: "bg-control", info: "bg-info", good: "bg-good", warn: "bg-warn", bad: "bg-bad" };
const SOFT: Record<Tone, string> = {
  neutral: "bg-sunken text-ink",
  info: "bg-info-soft text-info",
  good: "bg-good-soft text-good",
  warn: "bg-warn-soft text-warn",
  bad: "bg-bad-soft text-bad",
};

const TONES: Record<Exclude<Tone, "neutral">, string[]> = {
  good: ["VERIFIED", "PASS", "PASSED", "MET", "ACCEPTED", "CONFIRMED", "CHECKED", "READY_TO_CLOSE", "UP", "HEALTHY", "APPROVED", "SUCCEEDED"],
  info: ["RESOLVED", "COMPLETED", "ACTIVE", "PUBLISHED", "STAGING", "PENDING", "PARTIAL", "CONFIRMED_UNSPLIT", "EDIT"],
  warn: ["OPEN", "DRAFT", "P1", "UNKNOWN", "SKIP", "SKIPPED", "NOT_RUN", "HELD", "NO_CASE", "NO_TEST", "WAIVED", "PAUSED", "EXPIRING", "NOT_REPORTED", "STALE", "SUPERSEDED"],
  bad: ["BLOCKED", "DISPUTED", "FAIL", "FAILED", "ERROR", "REJECTED", "NOT_MET", "FAILED_IMPORT", "REVOKED", "RETRACTED", "DOWN", "EXPIRED"],
};

/**
 * A record reported done and not yet verified is between working and verified: its dot is a ring of the color of work, so that
 * planned (grey), in progress (blue), reported (blue ring) and verified (green) are told apart at a glance.
 */
const REPORTED = new Set(["RESOLVED", "COMPLETED"]);

/** How a state is colored; its name always stands beside the color. */
export function toneOf(state: string | null | undefined): Tone {
  const value = state?.toUpperCase() ?? "";
  return (Object.keys(TONES) as (keyof typeof TONES)[]).find((tone) => TONES[tone].includes(value)) ?? "neutral";
}

/** A state in a list or beside a value: a dot and its name. */
export const Status = ({ tone, state, children, className }: { tone?: Tone; state?: string | null; children: ReactNode; className?: string }) => (
  <span className={cx("inline-flex items-center gap-1.5 whitespace-nowrap", className)}>
    <span aria-hidden="true" className={cx("size-2 shrink-0 rounded-full", !tone && REPORTED.has(state?.toUpperCase() ?? "") ? "border-[1.5px] border-info" : DOT[tone ?? toneOf(state)])} />
    {children}
  </span>
);

/** A state that has to be seen at once, such as the one of the page itself. */
export const Badge = ({ tone, state, children, className }: { tone?: Tone; state?: string | null; children: ReactNode; className?: string }) => (
  <span className={cx("inline-flex min-h-6 items-center rounded-sm px-2 py-0.5 text-xs font-medium", SOFT[tone ?? toneOf(state)], className)}>{children}</span>
);

export type NoticeTone = Exclude<Tone, "neutral">;

/** A message that belongs to a part of the page. */
export const Notice = ({ tone = "info", title, children, actions, alert, live, focusTarget }: { tone?: NoticeTone; title?: ReactNode; children?: ReactNode; actions?: ReactNode; alert?: boolean; /** It appears while the page is used. */ live?: boolean; /** The page gives it the focus, such as the answer to a save. */ focusTarget?: boolean }) => (
  <div role={alert ? "alert" : live ? "status" : undefined} tabIndex={focusTarget ? -1 : undefined} className={cx("flex flex-wrap items-center gap-x-4 gap-y-2 rounded-md px-4 py-3", focusTarget && "outline-none", SOFT[tone])}>
    <div className="min-w-0 flex-1 basis-60 space-y-1">
      {title && <p className="font-semibold">{title}</p>}
      {children && <div className="text-ink">{children}</div>}
    </div>
    {actions}
  </div>
);
