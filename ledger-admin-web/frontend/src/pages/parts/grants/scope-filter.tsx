// SPDX-License-Identifier: AGPL-3.0-or-later
// The permissions to narrow by: any of the chosen ones counts, which the filters of the kit cannot say.
import { router } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { asAsked, askedFor } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Choice } from "@/ui/field";
import { type GrantsProps, groupOf, groupsOf } from "./model";

function Sheet({ chosen, onClose }: { chosen: string[]; onClose: () => void }) {
  const { scopes, filter, paging } = useProps<GrantsProps>();
  // the permissions that are asked for now, or else those of the page
  const [before] = useState(() => askedFor("/grants")?.getAll("scope").flatMap((value) => value.split(",")).filter(Boolean) ?? chosen);
  const [picked, setPicked] = useState(before);
  const apply = (scope: string[]) => {
    onClose();
    if ([...scope].sort().join() === [...before].sort().join()) return;
    const others = asAsked("/grants", {
      q: filter.q,
      host: filter.host,
      project: filter.project,
      status: filter.statusValue === "ANY" ? null : filter.statusValue.toLowerCase(),
      sort: filter.sortValue === "ALIAS" ? null : filter.sortValue.toLowerCase(),
      limit: paging.limit,
    });
    router.get(href("/grants", { ...others, scope: scope.join(",") }), {}, { preserveState: true, preserveScroll: true });
  };
  return (
    <Dialog open onClose={onClose} title={t("grants.filter.scope")} description={t("grants.filter.anySelected")}>
      {/* in the groups of the form that gives the permissions */}
      <div className="grid items-start gap-x-4 sm:grid-cols-2">
        {[null, ...groupsOf(scopes)].map((group) => (
          <fieldset key={group ?? ""} className="min-w-0 border-b py-2">
            <legend className={group ? "float-left w-full text-sm font-semibold" : "sr-only"}>{group ? label("grantGroup", group) : t("grants.filter.scope")}</legend>
            {scopes
              .filter((token) => groupOf(token) === group)
              .map((token) => (
                <Choice key={token} className="clear-both" label={label("scope", token)} checked={picked.includes(token)} onChange={(event) => setPicked(event.target.checked ? [...picked, token] : picked.filter((one) => one !== token))} />
              ))}
          </fieldset>
        ))}
      </div>
      {/* the list is longer than a short screen: the buttons stay at the bottom of the popup, the way forward at the right */}
      <DialogFooter>
        <Button look="ghost" onClick={() => apply([])}>
          {t("grants.filter.scopeReset")}
        </Button>
        <Button look="primary" onClick={() => apply(picked)}>
          {t("ui.apply")}
        </Button>
      </DialogFooter>
    </Dialog>
  );
}

export function ScopeFilter({ chosen }: { chosen: string[] }) {
  const [open, setOpen] = useState(false);
  const { sheet } = useKit();
  // a phone has room for the name alone beside the search and the other filters
  const state = chosen.length ? t("grants.filter.selected", chosen.length) : sheet ? null : t("common.any");
  return (
    <>
      <Button aria-haspopup="dialog" onClick={() => setOpen(true)} className={chosen.length ? "border-accent bg-accent-soft text-accent" : undefined}>
        {t("grants.filter.scope")}
        {state && `: ${state}`}
      </Button>
      {open && <Sheet chosen={chosen} onClose={() => setOpen(false)} />}
    </>
  );
}
