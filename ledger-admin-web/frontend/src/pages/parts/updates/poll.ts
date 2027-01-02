// SPDX-License-Identifier: AGPL-3.0-or-later
// While an update is staged or waits for the host, the status is asked again and again. A changed state loads the page anew:
// another version of the server brings its own scripts and styles.
import { useEffect, useState } from "react";
import { ask } from "@/lib/ask";
import { t } from "@/lib/i18n";

const POLL_MS = 2000;
const MAX_MS = 15000;

/** The state of the update that an answer holds; an answer that holds none cannot be read. */
async function snapshotOf(answer: Response): Promise<{ state: string; currentVersion?: string }> {
  const snapshot = (await answer.json()) as { state?: string; currentVersion?: string } | null;
  if (!snapshot?.state) throw new SyntaxError("the answer holds no update state");
  return { ...snapshot, state: snapshot.state };
}

/** What to tell while the status is followed: null as long as the server answers. */
export function useUpdatePoll(state: string, version: string): string | null {
  const [trouble, setTrouble] = useState<string | null>(null);
  useEffect(() => {
    if (state !== "STAGING" && state !== "PENDING") return undefined;
    const abort = new AbortController();
    let timer = 0;
    let failures = 0;
    const backOff = (text: string) => {
      failures = Math.min(failures + 1, 4);
      setTrouble(text);
      return Math.min(POLL_MS * 2 ** (failures - 1), MAX_MS);
    };
    const poll = async () => {
      let status = 0;
      let delay = POLL_MS;
      try {
        const answer = await ask("/updates/status", { cache: "no-store", headers: { Accept: "application/json" }, signal: abort.signal });
        status = answer.status;
        if (status === 401 || status === 403 || answer.redirected) return location.reload();
        if (answer.ok) {
          const snapshot = await snapshotOf(answer);
          // the page that asked has gone: what it would do with the answer, the next page does itself
          if (abort.signal.aborted) return undefined;
          failures = 0;
          setTrouble(null);
          if (snapshot.state !== state || (snapshot.currentVersion && snapshot.currentVersion !== version)) return location.reload();
        } else {
          delay = backOff(status >= 500 ? t("updates.poll.restarting") : t("updates.poll.failed", String(status)));
        }
      } catch (failure) {
        if (abort.signal.aborted) return undefined;
        console.error("the state of the update could not be read", failure);
        // an answer that is no status comes from a running server; only a lost connection means a restart
        delay = backOff(failure instanceof SyntaxError ? t("updates.poll.failed", String(status)) : t("updates.poll.restarting"));
      }
      if (!abort.signal.aborted) timer = window.setTimeout(poll, delay);
      return undefined;
    };
    timer = window.setTimeout(poll, POLL_MS);
    return () => {
      abort.abort();
      window.clearTimeout(timer);
    };
  }, [state, version]);
  return trouble;
}
