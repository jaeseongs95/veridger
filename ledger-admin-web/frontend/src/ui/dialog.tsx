// SPDX-License-Identifier: AGPL-3.0-or-later
import { Dialog as Base } from "@base-ui/react/dialog";
import { X } from "lucide-react";
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Button } from "./button";
import { cx } from "./cx";

/**
 * A task or a look aside that leaves the page where it is. A phone opens it as a sheet from the bottom, the other devices in the
 * middle, or as a panel at the right with `side` for longer content.
 */
export function Dialog({
  open,
  onClose,
  title,
  description,
  side,
  wide,
  children,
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
  const place = sheet
    ? "inset-x-0 bottom-0 max-h-[92dvh] rounded-t-lg pb-[env(safe-area-inset-bottom)] data-starting-style:translate-y-full data-ending-style:translate-y-full"
    : side
      ? "inset-y-0 right-0 w-full max-w-160 border-l data-starting-style:translate-x-full data-ending-style:translate-x-full"
      : cx(
          "top-1/2 left-1/2 max-h-[calc(100dvh-48px)] w-[calc(100vw-48px)] -translate-x-1/2 -translate-y-1/2 rounded-lg data-starting-style:opacity-0 data-ending-style:opacity-0",
          wide ? "max-w-240" : "max-w-130",
        );
  return (
    <Base.Root open={open} onOpenChange={(next) => !next && onClose()}>
      <Base.Portal>
        <Base.Backdrop className="fixed inset-0 z-40 bg-black/40 transition-opacity duration-200 data-ending-style:opacity-0 data-starting-style:opacity-0" />
        <Base.Popup className={cx("fixed z-50 flex flex-col bg-surface shadow-pop transition-[translate,opacity] duration-200", place)}>
          <header className="flex items-start gap-3 border-b px-5 py-4">
            <div className="min-w-0 flex-1 space-y-1">
              <Base.Title className="text-md font-semibold">{title}</Base.Title>
              {description && <Base.Description className="text-sm text-muted">{description}</Base.Description>}
            </div>
            <Base.Close render={<Button look="ghost" label={t("common.close")} icon={<X />} className="-my-1.5 -mr-2" />} />
          </header>
          <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain p-5">{children}</div>
        </Base.Popup>
      </Base.Portal>
    </Base.Root>
  );
}
