// SPDX-License-Identifier: AGPL-3.0-or-later
// The body of the page of one record, the same on every device: its content over the whole width, and what belongs to it behind buttons.
import { Info } from "lucide-react";
import { useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { PART_ROWS, PageRows } from "@/ui/more";
import type { DetailProps, Panel } from "./kit";

export function Detail({ aside, panels: given = [], children }: DetailProps) {
  const panels: Panel[] = [...given.filter((panel) => !!panel), { key: "details", title: t("item.metadata"), icon: <Info />, content: aside }];
  // a form of a popup leads back to the record with the name of the popup in the address
  const [open, setOpen] = useState<string | null>(() => panels.find((panel) => `#${panel.key}` === window.location.hash && panel.content !== undefined)?.key ?? null);
  const shown = panels.find((panel) => panel.key === open);
  // one button alone would take a whole line: it stands at the end of the first line of the content instead
  const alone = panels.length === 1;
  return (
    <div className={alone ? "flow-root" : "space-y-5"}>
      <div className={alone ? "float-right ml-3" : "flex flex-wrap gap-2"}>
        {panels.map((panel) => (
          <Button key={panel.key} icon={panel.icon} aria-haspopup="dialog" onClick={() => (panel.onSelect ? panel.onSelect() : setOpen(panel.key))}>
            {panel.title}
            {!!panel.hint && <span className="font-normal text-muted">{panel.hint}</span>}
          </Button>
        ))}
      </div>
      <div className="min-w-0 space-y-6">
        <PageRows value={PART_ROWS}>{children}</PageRows>
      </div>
      <Dialog open={!!shown} onClose={() => setOpen(null)} title={shown?.title ?? ""} wide={shown?.wide}>
        {shown && <div className="space-y-5">{shown.content}</div>}
      </Dialog>
    </div>
  );
}
