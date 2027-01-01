// SPDX-License-Identifier: AGPL-3.0-or-later
// A phone shows the groups first and the codes of one of them after it.
import { usePage } from "@inertiajs/react";
import { ChevronRight, Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { useCodeDialogs } from "@/pages/parts/codes/dialogs";
import { CodeList } from "@/pages/parts/codes/list";
import type { CodesProps } from "@/pages/parts/codes/types";
import { Link } from "@/ui/link";

const ALL = "ALL";

export default function CodesPage() {
  const { Page } = useKit();
  const { codes, groups } = useProps<CodesProps>();
  const { url } = usePage();
  // read once: a saved form comes back to /codes and keeps the page, so the group stays open
  const [chosen] = useState(() => new URLSearchParams(url.split("?")[1] ?? "").get("group"));
  const { add, edit, changeState, dialogs } = useCodeDialogs();
  const group = chosen && groups.includes(chosen) ? chosen : null;
  const name = group ? label("codeGroup", group) : t("codes.filter.all");
  return (
    <Page
      title={chosen ? name : t("nav.codes")}
      back={chosen ? { href: "/codes", label: t("nav.codes") } : undefined}
      description={t("codes.intro")}
      primary={{ label: t("codes.modal.addTitle"), icon: <Plus />, onSelect: () => add(group ?? groups[0] ?? "") }}
    >
      {chosen ? (
        <CodeList group={group} edit={edit} changeState={changeState} />
      ) : (
        <nav aria-label={t("codes.filter.groupLabel")}>
          <ul className="-mx-4 border-y bg-surface">
            {[...groups, ALL].map((one) => (
              <li key={one} className="border-b last:border-b-0">
                <Link href={href("/codes", { group: one })} className="flex min-h-12 items-center gap-2 px-4 -outline-offset-2">
                  <span className="min-w-0 flex-1">{one === ALL ? t("codes.filter.all") : label("codeGroup", one)}</span>
                  <span className="text-muted tabular-nums">{codes.filter((code) => one === ALL || code.group === one).length}</span>
                  <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted" />
                </Link>
              </li>
            ))}
          </ul>
        </nav>
      )}
      {dialogs}
    </Page>
  );
}
