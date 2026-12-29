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
import type { GrantsProps } from "./model";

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
      <div className="grid sm:grid-cols-2">
        {scopes.map((token) => (
          <Choice key={token} label={label("scope", token)} checked={picked.includes(token)} onChange={(event) => setPicked(event.target.checked ? [...picked, token] : picked.filter((one) => one !== token))} />
        ))}
      </div>
      <div className="flex gap-2 pt-4">
        <Button look="primary" onClick={() => apply(picked)}>
          {t("ui.apply")}
        </Button>
        <Button look="ghost" onClick={() => apply([])}>
          {t("ui.clear")}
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
