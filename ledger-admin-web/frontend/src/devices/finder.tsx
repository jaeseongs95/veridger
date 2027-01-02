// SPDX-License-Identifier: AGPL-3.0-or-later
// Finds a page or a record from anywhere, by its name or its number.
import { Combobox } from "@base-ui/react/combobox";
import { Dialog } from "@base-ui/react/dialog";
import { router } from "@inertiajs/react";
import { AppWindow, type LucideIcon, Search, X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { ask } from "@/lib/ask";
import { t } from "@/lib/i18n";
import { holdComposingEnter } from "@/lib/ime";
import { stateLabel, label } from "@/lib/labels";
import { useLate } from "@/lib/late";
import { href, recordHref } from "@/lib/links";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Status } from "@/ui/status";
import { useKit } from "./kit";
import { navHref, navLabel } from "./nav";
import { useNav } from "./shared";

interface Hit {
  entity: string;
  id: string;
  title: string;
  state: string;
}

interface Found {
  text: string;
  hits: Hit[];
  more: boolean;
  failed?: boolean;
}

interface Target {
  key: string;
  title: string;
  address: string;
  hit?: Hit;
  /** The sign of a page, the one that it has in the menu. */
  icon?: LucideIcon;
}

/** The records that were found last in this browser. */
const RECENT = "veridger.found";

function recent(): Hit[] {
  try {
    const kept: unknown = JSON.parse(localStorage.getItem(RECENT) ?? "[]");
    return Array.isArray(kept)
      ? kept.filter((one): one is Hit => ["entity", "id", "title", "state"].every((name) => typeof one?.[name] === "string"))
      : [];
  } catch (failure) {
    console.error("the records found before could not be read", failure); // the storage is blocked
    return [];
  }
}

function remember(hit: Hit): void {
  try {
    localStorage.setItem(RECENT, JSON.stringify([hit, ...recent().filter((one) => one.id !== hit.id)]));
  } catch (failure) {
    console.error("the found record could not be kept", failure); // it is only not shown the next time
  }
}

const NOTHING: Found = { text: "", hits: [], more: false };
/** How long the typing has to rest before the server is asked. */
const REST_MILLIS = 200;

async function search(text: string, project: string | null, signal: AbortSignal): Promise<Found> {
  const answer = await ask(href("/api/search", { q: text, project }), {
    cache: "no-store",
    headers: { Accept: "application/json" },
    signal,
  });
  if (!answer.ok) throw new Error(`the search answered ${answer.status}`);
  const { items, more } = (await answer.json()) as { items: Hit[]; more: boolean };
  return { text, hits: items, more };
}

/** The records whose text has the words, those of the present project if there is one. */
function useRecords(text: string, project: string | null): [found: Found, retry: () => void] {
  const [found, setFound] = useState<Found>(NOTHING);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!text) {
      setFound(NOTHING);
      return undefined;
    }
    const request = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const answer = await search(text, project, request.signal);
        // an answer of words that were replaced must not stand over that of the newer ones
        if (!request.signal.aborted) setFound(answer);
      } catch (failure) {
        if (request.signal.aborted) return;
        console.error("the search failed", failure);
        setFound({ text, hits: [], more: false, failed: true });
      }
    }, REST_MILLIS);
    return () => {
      clearTimeout(timer);
      request.abort();
    };
  }, [text, project, attempt]);
  // the failed answer goes, so that the list waits again for the same words
  const retry = () => {
    setFound(NOTHING);
    setAttempt((before) => before + 1);
  };
  return [found, retry];
}

function Results({ onClose }: { onClose: () => void }) {
  const { touch } = useKit();
  const { groups, project } = useNav();
  const [typed, setTyped] = useState("");
  // the list follows the words at once: the first answer is chosen for Enter only where no older list stood under the new words
  const text = typed.trim();
  const [found, retry] = useRecords(text, project);
  const input = useRef<HTMLInputElement>(null);
  const pages: Target[] = groups
    .flatMap((group) => group.items)
    .map((item) => ({ key: item.key, title: navLabel(item), address: navHref(item, project), icon: item.icon }))
    .filter((page) => page.title.toLowerCase().includes(text.toLowerCase()));
  const [before] = useState(recent);
  const waiting = text !== found.text;
  // the answer of older words is neither shown nor open to Enter
  const records: Target[] = (!text ? before : waiting ? [] : found.hits).flatMap((hit) => {
    const address = recordHref(hit.entity, hit.id);
    return address ? [{ key: hit.id, title: hit.title, address, hit }] : [];
  });
  const items = [...records, ...pages];
  const late = useLate(waiting);
  return (
    <Combobox.Root
      inline
      open
      autoHighlight
      items={items}
      filter={null}
      itemToStringLabel={(target: Target) => target.title}
      value={null}
      inputValue={typed}
      onInputValueChange={(value, { reason }) => reason !== "item-press" && setTyped(value)}
      onValueChange={(target: Target | null) => {
        if (!target) return;
        if (target.hit) remember(target.hit);
        onClose();
        router.visit(target.address);
      }}
    >
      <div className="relative border-b">
        <Search aria-hidden="true" className="absolute top-1/2 left-4 size-4 -translate-y-1/2 text-muted" />
        <Combobox.Input
          ref={input}
          onKeyDown={holdComposingEnter}
          aria-label={t("ui.find")}
          placeholder={t("ui.find.hint")}
          maxLength={200}
          className="h-14 w-full rounded-t-lg bg-transparent pr-14 pl-11 text-base -outline-offset-2"
        />
      </div>
      <output className="block px-4 pt-3 text-sm text-muted empty:hidden">
        {late
          ? t("ui.find.busy")
          : found.failed && !waiting
            ? t("ui.find.failed")
            : items.length === 0 && !waiting
              ? t("ui.nothingFound")
              : found.more && !waiting
                ? t("ui.find.more")
                : null}
      </output>
      {found.failed && !waiting && (
        <div className="px-4 pt-2">
          <Button
            onClick={() => {
              // the button goes with the message, so the focus goes back to the words
              input.current?.focus();
              retry();
            }}
          >
            {t("error.page.retry")}
          </Button>
        </div>
      )}
      <Combobox.List aria-busy={waiting} className="min-h-0 flex-1 overflow-y-auto overscroll-contain p-2">
        {(target: Target) => (
          <Combobox.Item
            key={target.key}
            value={target}
            className={cx(
              "flex cursor-default items-center gap-3 rounded-md px-3 py-1.5 item-highlight select-none",
              touch ? "min-h-12" : "min-h-10 text-sm",
            )}
          >
            <span className="min-w-0 flex-1">
              <span className="line-clamp-2">{target.title}</span>
              {target.hit && (
                <span className="block text-xs text-muted">
                  {label("entity", target.hit.entity)} · {target.hit.id}
                </span>
              )}
            </span>
            {target.hit ? <Status state={target.hit.state}>{stateLabel(target.hit.entity, target.hit.state)}</Status> : (
              // a page is told from a record by its sign in the menu, not by a word repeated on every row
              <span className="text-muted">
                {target.icon ? <target.icon aria-hidden="true" className="size-4" /> : <AppWindow aria-hidden="true" className="size-4" />}
                <span className="sr-only">{t("ui.find.page")}</span>
              </span>
            )}
          </Combobox.Item>
        )}
      </Combobox.List>
    </Combobox.Root>
  );
}

const editable = (target: EventTarget | null) =>
  target instanceof HTMLElement && !!target.closest("input, textarea, select, [contenteditable]");

/** The button of the search. Ctrl+K opens it from anywhere, "/" where nothing is typed into. */
export function Finder({ wide, className }: { /** Says what it is for and which keys open it. */ wide?: boolean; className?: string }) {
  const { sheet } = useKit();
  const [open, setOpen] = useState(false);
  useEffect(() => {
    const pressed = (event: KeyboardEvent) => {
      if (event.isComposing || event.altKey || document.querySelector("[role=dialog], [role=alertdialog]")) return;
      const quick = event.key === "/" && !event.ctrlKey && !event.metaKey && !editable(event.target);
      if (!quick && !((event.ctrlKey || event.metaKey) && !event.shiftKey && event.key.toLowerCase() === "k")) return;
      event.preventDefault();
      setOpen(true);
    };
    document.addEventListener("keydown", pressed);
    return () => document.removeEventListener("keydown", pressed);
  }, []);
  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Trigger
        render={
          wide ? (
            <button
              type="button"
              aria-keyshortcuts="Control+K"
              className={cx(
                "flex h-8 items-center gap-2.5 rounded-md border border-control bg-surface px-2.5 text-sm text-muted hover:text-ink",
                className,
              )}
            >
              <Search aria-hidden="true" className="size-4" />
              <span className="flex-1 text-left">{t("ui.find")}</span>
              <kbd aria-hidden="true" className="font-sans text-xs">Ctrl K</kbd>
            </button>
          ) : (
            <Button look="ghost" label={t("ui.find")} title={`${t("ui.find")} (Ctrl+K)`} icon={<Search />} className={className} />
          )
        }
      />
      <Dialog.Portal>
        <Dialog.Backdrop className="fixed inset-0 z-40 bg-black/40 transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0" />
        <Dialog.Popup
          aria-modal="true"
          className={cx(
            "fixed z-50 flex flex-col bg-surface shadow-pop transition-opacity duration-150 data-ending-style:opacity-0 data-starting-style:opacity-0",
            sheet ? "inset-0" : "top-[12dvh] left-1/2 max-h-[70dvh] w-[calc(100vw-48px)] max-w-160 -translate-x-1/2 rounded-lg",
          )}
        >
          <Dialog.Title className="sr-only">{t("ui.find")}</Dialog.Title>
          <Results onClose={() => setOpen(false)} />
          <Dialog.Close render={<Button look="ghost" label={t("common.close")} icon={<X />} className="absolute top-1.5 right-2" />} />
        </Dialog.Popup>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
