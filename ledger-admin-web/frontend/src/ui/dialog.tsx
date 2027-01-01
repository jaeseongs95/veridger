// SPDX-License-Identifier: AGPL-3.0-or-later
import { Dialog as Base } from "@base-ui/react/dialog";
import { X } from "lucide-react";
import { Fragment, type ReactNode, useCallback, useLayoutEffect, useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Button } from "./button";
import { cx } from "./cx";
import { FooterPlace } from "./dialog-footer";
import { DialogForms, keepFocus, wayBack } from "./dialog-state";
import { useLeaveGuard } from "./leave-guard";
import { Lock } from "./lock";
import { useScrollStop } from "./scrolls";

/** Before something is destroyed the focus starts at the way out of it, else at the first field. */
const WAY_OUT = "[data-way-out] button:not(:disabled)";
/**
 * Where the focus starts otherwise: the first in the order of the page of the chosen tab and the fields. A range input, such as
 * the one that sets the width of a column, and an input that the keyboard does not reach are only helpers of something else.
 */
const FIELD =
  '[role=tab][aria-selected=true], input:not([type=hidden], [type=range], [tabindex="-1"], :disabled), select:not([tabindex="-1"], :disabled), textarea:not(:disabled)';

/** When what has the focus goes away in an open dialog, such as a form that was saved, the focus stays inside instead of on the page. */
function holdFocus(box: HTMLElement) {
  // the foot stands beside the content, and a button there goes away as well
  const popup = box.parentElement ?? box;
  const observer = new MutationObserver(() => {
    if (document.activeElement === document.body && box.closest("[data-open]")) box.focus();
  });
  observer.observe(popup, { childList: true, subtree: true });
  return () => observer.disconnect();
}

/**
 * A task or a look aside that leaves the page where it is. A phone opens it as a sheet from the bottom, the other devices in the
 * middle, or as a panel at the right with `side` for longer content.
 * On a touch screen the focus does not start at a field, because that would open the keyboard. Closing it over input that was not saved
 * asks first, and it stays while its form is being sent.
 * What opened it is mostly gone once it closes, and its texts with it: it keeps what it showed last until it has left the screen.
 */
export function Dialog({
  open,
  onClose,
  side,
  ...now
}: {
  open: boolean;
  onClose: () => void;
  title: string;
  description?: ReactNode;
  side?: boolean;
  wide?: boolean;
  children: ReactNode;
}) {
  const { sheet } = useKit();
  const last = useRef(now);
  const opening = useRef({ open, times: 0 });
  if (open) last.current = now;
  if (open && !opening.current.open) opening.current.times++;
  opening.current.open = open;
  const { title, description, wide, children } = last.current;
  const content = useRef<HTMLDivElement>(null);
  const inside = useCallback((box: HTMLDivElement) => {
    content.current = box;
    return holdFocus(box);
  }, []);
  // a dialog that is mounted only while it is open goes away without closing, so the focus is given back from here as well
  const way = useRef<HTMLElement[]>([]);
  useLayoutEffect(() => {
    if (!open) return undefined;
    way.current = wayBack(content.current?.closest("[role=dialog]"));
    return () => keepFocus(false, way.current);
  }, [open]);
  const { guard, question } = useLeaveGuard(onClose);
  const [foot, setFoot] = useState<HTMLFieldSetElement | null>(null);
  const place = sheet
    ? "inset-x-0 bottom-0 max-h-[92dvh] rounded-t-lg [@media(max-height:500px)]:max-h-dvh pb-[env(safe-area-inset-bottom)] data-starting-style:translate-y-full data-ending-style:translate-y-full"
    : side
      ? "inset-y-0 right-0 w-full max-w-160 border-l data-starting-style:translate-x-full data-ending-style:translate-x-full"
      : cx(
          "top-1/2 left-1/2 max-h-[calc(100dvh-48px)] w-[calc(100vw-48px)] [@media(max-height:500px)]:max-h-dvh -translate-x-1/2 -translate-y-1/2 rounded-lg data-starting-style:opacity-0 data-ending-style:opacity-0",
          wide ? "max-w-240" : "max-w-130",
        );
  return (
    <Base.Root open={open} onOpenChange={(shown) => !shown && guard.leave()} onOpenChangeComplete={(shown) => keepFocus(shown, way.current)}>
      <Base.Portal>
        <Base.Backdrop className="fixed inset-0 z-40 bg-black/40 transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0" />
        <Base.Popup
          aria-modal="true"
          initialFocus={(type) => (type !== "touch" && (content.current?.parentElement?.querySelector<HTMLElement>(WAY_OUT) ?? content.current?.querySelector<HTMLElement>(FIELD))) || true}
          className={cx("fixed z-50 flex flex-col bg-surface shadow-pop transition-[translate,opacity] duration-200", place)}
        >
          {/* a low screen, such as a phone on its side, gives the content the room of the margins */}
          <header className="flex items-start gap-3 border-b px-5 py-4 [@media(max-height:500px)]:py-2">
            <div className="min-w-0 flex-1 space-y-1">
              <Heading>{title}</Heading>
              {description && <Base.Description className="text-sm text-muted">{description}</Base.Description>}
            </div>
            <Base.Close render={<Button look="ghost" label={t("common.close")} icon={<X />} className="-my-1.5 -mr-2" />} />
          </header>
          <Content inside={inside} open={open} name={title}>
            <DialogForms value={guard}>
              <FooterPlace value={foot}>
                {/* opened again before it has left, it starts anew; its page may be old, such as after a return of the browser */}
                <Lock>
                  <Fragment key={opening.current.times}>{children}</Fragment>
                </Lock>
              </FooterPlace>
            </DialogForms>
          </Content>
          {/* the actions of the content are drawn here: after it in the order of the focus, and never over it */}
          <Lock ref={setFoot} inert={!open} className="border-t px-5 py-3 empty:hidden" />
          {question}
        </Base.Popup>
      </Base.Portal>
    </Base.Root>
  );
}

/**
 * What a dialog holds. The focus can always be put here; the keyboard stops here only where there is something to scroll to, since
 * a long text may have no control inside that would bring the rest of it into view.
 */
function Content({ inside, open, name, children }: { inside: (box: HTMLDivElement) => () => void; open: boolean; name: string; children: ReactNode }) {
  const { ref, tabIndex = -1 } = useScrollStop<HTMLDivElement>();
  const place = useCallback(
    (box: HTMLDivElement) => {
      ref.current = box;
      return inside(box);
    },
    [ref, inside],
  );
  const stop = tabIndex === 0;
  return (
    <div
      ref={place}
      tabIndex={tabIndex}
      role={stop ? "group" : undefined}
      aria-label={stop ? name : undefined}
      inert={!open}
      className={cx("min-h-0 flex-1 overflow-y-auto overscroll-contain p-5", stop ? "-outline-offset-2" : "outline-none")}
    >
      {children}
    </div>
  );
}

/**
 * The name of a dialog. A long one is never cut: past four lines it scrolls in its own place, by the keyboard too, and the half
 * line at the bottom tells that it goes on.
 */
function Heading({ children }: { children: ReactNode }) {
  const { ref, tabIndex } = useScrollStop<HTMLHeadingElement>();
  return (
    <Base.Title ref={ref} tabIndex={tabIndex} className="max-h-[4.5lh] overflow-y-auto text-md font-semibold wrap-anywhere">
      {children}
    </Base.Title>
  );
}
