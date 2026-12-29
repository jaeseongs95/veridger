// SPDX-License-Identifier: AGPL-3.0-or-later
import { Info } from "lucide-react";
import { type ReactNode, useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";

/** The properties of a test case or a run behind a button that stands with the states of the page, not on a line of its own. */
export function InfoButton({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button look="ghost" icon={<Info />} aria-haspopup="dialog" onClick={() => setOpen(true)}>
        {t("item.metadata")}
      </Button>
      <Dialog open={open} onClose={() => setOpen(false)} title={t("item.metadata")}>
        <div className="space-y-5">{children}</div>
      </Dialog>
    </>
  );
}
