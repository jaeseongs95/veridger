// SPDX-License-Identifier: AGPL-3.0-or-later
// The whole menu of a tablet and a phone.
import { Dialog as Base } from "@base-ui/react/dialog";
import { Link } from "@inertiajs/react";
import { X } from "lucide-react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { useEdges } from "@/ui/edges";
import { groupLabel, navHref, navLabel } from "./nav";
import { useNav } from "./shared";

export function NavPanel({ open, onClose, footer, full }: { open: boolean; onClose: () => void; footer?: ReactNode; /** Takes the whole screen. */ full?: boolean }) {
  const { groups, current, project } = useNav();
  // the menu is drawn only while the panel is open: the state tells when it is there, the ref gives it to the fading
  const box = useRef<HTMLElement | null>(null);
  const [menu, setMenu] = useState<HTMLElement | null>(null);
  const edges = useEdges(box, menu, true);
  // the item of the page is in sight when the menu opens, and the faded end tells that more of the menu is below
  useEffect(() => {
    menu?.querySelector("[aria-current=page]")?.scrollIntoView({ block: "nearest" });
  }, [menu]);
  return (
    <Base.Root open={open} onOpenChange={(next) => !next && onClose()}>
      <Base.Portal>
        <Base.Backdrop className="fixed inset-0 z-40 bg-black/40 transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0" />
        <Base.Popup
          aria-modal="true"
          className={`fixed inset-y-0 left-0 z-50 flex flex-col bg-surface shadow-pop transition-[translate] duration-200 data-ending-style:-translate-x-full data-starting-style:-translate-x-full ${full ? "w-full pb-[env(safe-area-inset-bottom)]" : "w-80"}`}
        >
          <header className="flex h-14 shrink-0 items-center border-b pr-2 pl-5">
            <Base.Title className="flex-1 text-md font-semibold">{t("nav.bottom.menu")}</Base.Title>
            <Base.Close render={<Button look="ghost" label={t("nav.menu.close")} icon={<X />} />} />
          </header>
          <nav
            ref={(node) => {
              box.current = node;
              setMenu(node);
            }}
            aria-label={t("nav.label")} className={cx("min-h-0 flex-1 space-y-5 overflow-y-auto overscroll-contain px-3 py-4", edges)}>
            {groups.map((group) => (
              <div key={group.key}>
                <p className="px-2 pb-1 text-sm font-medium text-muted">{groupLabel(group)}</p>
                <ul className="grid grid-cols-[repeat(auto-fill,minmax(8rem,1fr))] gap-1">
                  {group.items.map((item) => (
                    <li key={item.key}>
                      <Link
                        href={navHref(item, project)}
                        onClick={onClose}
                        aria-current={item === current ? "page" : undefined}
                        className="flex min-h-11 scroll-my-12 items-center gap-2.5 rounded-md px-2 aria-[current]:bg-accent-soft aria-[current]:font-medium aria-[current]:text-accent"
                      >
                        <item.icon aria-hidden="true" className="size-5 shrink-0 text-muted" />
                        <span className="min-w-0">{navLabel(item)}</span>
                      </Link>
                    </li>
                  ))}
                </ul>
              </div>
            ))}
            {footer}
          </nav>
        </Base.Popup>
      </Base.Portal>
    </Base.Root>
  );
}
