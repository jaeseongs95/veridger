// SPDX-License-Identifier: AGPL-3.0-or-later
// The permissions to narrow by: any of the chosen ones counts, which the filters of the kit cannot say.
import { router } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Choice } from "@/ui/field";
import { type GrantsProps, groupOf, groupsOf } from "./model";

function Sheet({ chosen, onClose }: { chosen: string[]; onClose: () => void }) {
  const { scopes, filter, paging } = useProps<GrantsProps>();
  const [picked, setPicked] = useState(chosen);
  const apply = (scope: string[]) => {
    onClose();
    router.get(
      href("/grants", {
        q: filter.q,
        host: filter.host,
        project: filter.project,
        scope: scope.join(","),
        status: filter.statusValue === "ANY" ? null : filter.statusValue.toLowerCase(),
        sort: filter.sortValue === "ALIAS" ? null : filter.sortValue.toLowerCase(),
        limit: paging.limit,
      }),
      {},
      { preserveScroll: true },
    );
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
      <div className="sticky -bottom-5 z-10 -mx-5 mt-4 flex justify-end gap-2 border-t bg-surface px-5 py-3">
        <Button look="ghost" onClick={() => apply([])}>
          {t("grants.filter.scopeReset")}
        </Button>
        <Button look="primary" onClick={() => apply(picked)}>
          {t("ui.apply")}
        </Button>
      </div>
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
