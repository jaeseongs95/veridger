// SPDX-License-Identifier: AGPL-3.0-or-later
// Finds a record of the project by number or title and links it to the milestone.
import { useEffect, useRef, useState } from "react";
import { useProps } from "@/lib/app";
import { ask } from "@/lib/ask";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { useLate } from "@/lib/late";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Choice, Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Notice } from "@/ui/status";
import { Code } from "@/ui/text";
import type { WorkspaceProps } from "./types";

interface Candidate {
  id: string;
  title: string;
  state: string;
  linked: boolean;
}

/** The records that the search finds, or that the sign-in has ended; any other answer is a failure. */
async function candidatesAt(address: string, signal: AbortSignal): Promise<Candidate[] | "signedOut"> {
  const response = await ask(address, { cache: "no-store", headers: { Accept: "application/json" }, signal });
  if (response.status === 401 || (response.redirected && new URL(response.url).pathname === "/login")) return "signedOut";
  if (!response.ok) throw new Error(`the search was answered with ${response.status}`);
  return (await response.json()) as Candidate[];
}

export function LinkDialog({ onClose }: { onClose: () => void }) {
  const { kind, project, milestone, shownParameters } = useProps<WorkspaceProps>();
  const form = usePageForm("/milestones/workspace/relationships", { itemId: "" }, { hidden: shownParameters, onSaved: onClose });
  const [text, setText] = useState("");
  const [found, setFound] = useState<Candidate[] | "failed" | "signedOut" | null>(null);
  const [waiting, setWaiting] = useState(false);
  const late = useLate(waiting);
  const input = useRef<HTMLInputElement>(null);
  const pending = useRef<{ timer?: ReturnType<typeof setTimeout>; request?: AbortController }>({});
  const stop = () => {
    clearTimeout(pending.current.timer);
    pending.current.request?.abort();
  };
  useEffect(() => stop, []);
  const search = (typed: string) => {
    setText(typed);
    // only a record that is in the results can be sent
    form.set("itemId", "");
    stop();
    const q = typed.trim();
    setWaiting(!!q);
    if (!q) {
      setFound(null);
      return;
    }
    pending.current.timer = setTimeout(async () => {
      const request = new AbortController();
      pending.current.request = request;
      try {
        const answered = await candidatesAt(
          href("/milestones/workspace/candidates", { project, milestoneId: milestone.id, kind, q }),
          request.signal,
        );
        if (request.signal.aborted) return;
        setFound(answered);
      } catch (failure) {
        if (request.signal.aborted) return;
        console.error("Failed to find records to link", failure);
        setFound("failed");
      }
      setWaiting(false);
    }, 300);
  };
  const title = t("milestones.link.title", label("entity", kind));
  // the answer of older words is neither told nor offered while the typed ones are being looked for
  const answered = waiting
    ? ""
    : found === null
      ? t("milestones.link.start")
      : found === "signedOut"
        ? ""
        : found === "failed"
          ? t("milestones.link.failed")
          : found.length === 0
            ? t("milestones.link.none")
            : t("milestones.link.found", found.length);
  const status = late ? t("ui.find.busy") : answered;
  return (
    <Dialog open onClose={onClose} title={title}>
      <Form form={form} save={t("milestones.link.submit")} blocked={!form.data.itemId}>
        <Field label={t("milestones.link.search")} hint={t("milestones.link.hint")}>
          {(control) => (
            <Input
              {...control}
              ref={input}
              type="search"
              maxLength={200}
              value={text}
              onChange={(event) => search(event.target.value)}
              // Enter must not send the form while a record is being looked for
              onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
            />
          )}
        </Field>
        <output className="block text-sm text-muted">
          {status}
        </output>
        {found === "failed" && !waiting && (
          <Button
            onClick={() => {
              // the button goes with the failure, so the focus goes back to the words
              input.current?.focus();
              search(text);
            }}
          >
            {t("error.page.retry")}
          </Button>
        )}
        {found === "signedOut" && (
          <Notice tone="bad" alert>
            {t("navigation.sessionExpired")}
          </Notice>
        )}
        {!waiting && Array.isArray(found) && found.length > 0 && (
          <div role="radiogroup" aria-label={title} className="divide-y">
            {found.map((one) => (
              <Choice
                key={one.id}
                type="radio"
                name="itemId"
                value={one.id}
                disabled={one.linked}
                checked={form.data.itemId === one.id}
                onChange={() => form.set("itemId", one.id)}
                label={
                  <>
                    <Code className="mr-2 text-muted">{one.id}</Code>
                    {one.title}
                  </>
                }
                hint={one.linked ? t("milestones.link.linked") : one.state}
              />
            ))}
          </div>
        )}
      </Form>
    </Dialog>
  );
}
